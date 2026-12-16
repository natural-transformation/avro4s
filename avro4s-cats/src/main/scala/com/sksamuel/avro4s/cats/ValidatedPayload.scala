package com.sksamuel.avro4s.cats

import com.sksamuel.avro4s.Avro4sConfigurationException
import com.sksamuel.avro4s.avroutils.SchemaCopy
import com.sksamuel.avro4s.decoders.FieldSchemas
import org.apache.avro.Schema
import org.apache.avro.Schema.Type.*

import java.util.IdentityHashMap
import scala.jdk.CollectionConverters.*

private[cats] object ValidatedPayload {
  private def originalName(field: Schema.Field): String =
    Option(SchemaCopy.originalName(field)).getOrElse(field.name())

  // An old default need not fit the codec's type, e.g. null for a now required string.
  // Avro still uses the original wire schema for resolution and serialization.
  private def codecField(field: Schema.Field, schema: Schema): Schema.Field = {
    val copy = new Schema.Field(field.name(), schema, field.doc(), null, field.order())
    field.aliases().asScala.foreach(copy.addAlias)
    copy.addAllProps(field)
    copy
  }

  private def renamedFields(wire: Schema, expected: Schema): List[(Schema.Field, Schema.Field)] =
    for {
      param <- expected.getFields.asScala.toList
      if SchemaCopy.fieldFor(wire, originalName(param)) == null && wire.getField(param.name()) == null
      old <- param.aliases().asScala.iterator.map(SchemaCopy.fieldFor(wire, _)).find(_ != null)
    } yield param -> old

  private def optional(union: Schema): Boolean =
    union.getTypes.size() == 2 && union.isNullable

  private def element(union: Schema): Schema =
    union.getTypes.asScala.find(_.getType != NULL).get

  /**
    * Avro writes wrapper payloads by record position but selects a union or enum
    * index by name. Keep the supplied fields and logical types. The Scala codecs
    * need the derived order to emit the same symbol and branch names as 5.4.0.
    * The original supplied schema remains the wire schema.
    */
  def codecSchema(supplied: Schema, derived: Schema, writing: Boolean): Schema = {
    if (supplied == derived) return supplied
    // The same Avro record may be projected into different Scala types.
    val records = new IdentityHashMap[Schema, IdentityHashMap[Schema, Schema]]()

    def align(wire: Schema, expected: Schema): Schema = {
      if (wire eq expected) return wire
      def withProps(copy: Schema): Schema = {
        copy.addAllProps(wire)
        copy
      }

      (wire.getType, expected.getType) match {
        case (RECORD, RECORD) =>
          val copies = records.computeIfAbsent(wire, _ => new IdentityHashMap[Schema, Schema]())
          val seen = copies.get(expected)
          if (seen != null) return seen
          val record = Schema.createRecord(wire.getName, wire.getDoc, wire.getNamespace, wire.isError)
          copies.put(expected, record)
          wire.getAliases.asScala.foreach(record.addAlias(_, ""))
          val renamed = renamedFields(wire, expected)
          val fields = wire.getFields.asScala.map { field =>
            val named = SchemaCopy.fieldFor(expected, originalName(field))
            if (named != null) codecField(field, align(field.schema(), named.schema()))
            else if (!writing) codecField(field, field.schema())
            else renamed.collect { case (param, old) if old eq field => param } match {
              case Nil => codecField(field, field.schema())
              case List(param) => codecField(param, align(field.schema(), param.schema()))
              case _ => throw new Avro4sConfigurationException(
                s"Multiple parameters would write field '${field.name()}' in ${expected.getFullName}")
            }
          }
          // On reads every parameter can interpret the same old value independently.
          // These additional fields are never part of a writer's positional layout.
          val aliases = if (writing) Nil else renamed.map { (param, old) =>
            codecField(param, align(old.schema(), param.schema()))
          }
          record.setFields((fields ++ aliases).asJava)
          withProps(record)
        case (ARRAY, ARRAY) =>
          withProps(Schema.createArray(align(wire.getElementType, expected.getElementType)))
        case (MAP, MAP) =>
          withProps(Schema.createMap(align(wire.getValueType, expected.getValueType)))
        case (UNION, UNION) =>
          val ordered = if (writing) FieldSchemas.RawField.unionForWrite(wire, expected) else expected
          val branches = ordered.getTypes.asScala.map { branch =>
            val index = wire.getIndexNamed(branch.getFullName)
            if (index != null) align(wire.getTypes.get(index), branch)
            else if (writing && optional(wire) && optional(expected)) align(element(wire), branch)
            else branch
          }
          withProps(Schema.createUnion(branches.asJava))
        // Adapt only a single nullable alternative. A wider union may hold
        // several representations of the same logical type.
        case (UNION, _) if writing && optional(wire) =>
          align(element(wire), expected)
        case (_, UNION) if writing && wire.getType != NULL && optional(expected) =>
          Schema.createUnion(expected.getTypes.asScala.map { branch =>
            if (branch.getType == NULL) branch else align(wire, branch)
          }.asJava)
        // On reads decodeRaw still needs both original units, including
        // those of a branch whose codec is incompatible with the writer.
        case _ if !writing => expected
        // Avro selects a nullable enum by full name. The Scala encoder
        // still needs its own symbol order to produce the right symbol.
        case (ENUM, ENUM) if wire.getFullName != expected.getFullName =>
          withProps(Schema.createEnum(wire.getName, wire.getDoc, wire.getNamespace, expected.getEnumSymbols))
        case (ENUM, ENUM) => expected
        case (a, b) if a == b && wire.getProp("logicalType") == null && expected.getProp("logicalType") != null =>
          expected
        case _ => wire
      }
    }

    align(supplied, derived)
  }
}
