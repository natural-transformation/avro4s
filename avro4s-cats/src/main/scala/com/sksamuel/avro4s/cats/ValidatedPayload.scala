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

  private def namedField(wire: Schema, param: Schema.Field): Option[Schema.Field] =
    Option(SchemaCopy.fieldFor(wire, originalName(param))).orElse(Option(wire.getField(param.name())))

  private def aliasedField(wire: Schema, param: Schema.Field): Option[Schema.Field] =
    param.aliases().asScala.iterator.map(SchemaCopy.fieldFor(wire, _)).find(_ != null)

  private def optional(union: Schema): Boolean =
    union.getTypes.size() == 2 && union.isNullable

  private def element(union: Schema): Schema =
    union.getTypes.asScala.find(_.getType != NULL).get

  /**
    * Readers start with the derived Scala fields and add the supplied names
    * as aliases so each parameter can find its value in the input record.
    * Avro writes wrapper payloads by record position but selects a union or enum
    * index by name. Keep the supplied fields and logical types. The Scala codecs
    * need the derived order to emit the same symbol and branch names as 5.4.0.
    * The original supplied schema remains the wire schema.
    */
  def codecSchema(supplied: Schema, derived: Schema, writing: Boolean): Schema = {
    if (supplied == derived) return supplied
    // The same Avro record may be projected into different Scala types.
    val records = new IdentityHashMap[Schema, IdentityHashMap[Schema, Schema]]()

    // Keep every Scala field, including absent parameters and independent
    // interpretations of a shared alias. The record decoder looks up the
    // actual position and units in each input record.
    def readerFields(wire: Schema, expected: Schema) =
      expected.getFields.asScala.map { param =>
        val source = namedField(wire, param).orElse(aliasedField(wire, param))
        val child = source.fold(param.schema())(field => align(field.schema(), param.schema()))
        val copy = codecField(param, child)
        // A caller can supply a mapped schema even when the record itself
        // has lost its avro4s.originalName properties.
        source.foreach { field =>
          if (field.name() != param.name()) copy.addAlias(field.name())
          field.aliases().asScala.foreach(copy.addAlias)
        }
        copy
      }.asJava

    def writerFields(wire: Schema, expected: Schema) = {
      val renamed = for {
        param <- expected.getFields.asScala.toList
        if namedField(wire, param).isEmpty
        old <- aliasedField(wire, param)
      } yield param -> old
      wire.getFields.asScala.map { field =>
        val named = SchemaCopy.fieldFor(expected, originalName(field))
        if (named != null) {
          val copy = codecField(field, align(field.schema(), named.schema()))
          SchemaCopy.inheritOriginalName(copy, named)
          copy
        } else renamed.collect { case (param, old) if old eq field => param } match {
          case Nil => codecField(field, field.schema())
          case List(param) => codecField(param, align(field.schema(), param.schema()))
          case _ => throw new Avro4sConfigurationException(
            s"Multiple parameters would write field '${field.name()}' in ${expected.getFullName}")
        }
      }.asJava
    }

    def align(wire: Schema, expected: Schema): Schema = {
      if (wire eq expected) return wire
      val base = if (writing) wire else expected
      def withProps(copy: Schema): Schema = {
        copy.addAllProps(base)
        copy
      }

      (wire.getType, expected.getType) match {
        case (RECORD, RECORD) =>
          val copies = records.computeIfAbsent(wire, _ => new IdentityHashMap[Schema, Schema]())
          val seen = copies.get(expected)
          if (seen != null) return seen
          val record = Schema.createRecord(base.getName, base.getDoc, base.getNamespace, base.isError)
          copies.put(expected, record)
          base.getAliases.asScala.foreach(record.addAlias(_, ""))
          record.setFields(if (writing) writerFields(wire, expected) else readerFields(wire, expected))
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
        // Use the same logical and physical branch selection as an Option.
        // A single named alternative can have an external name. Never infer
        // a record from its shape when several alternatives are available.
        case (UNION, _) if writing =>
          val selected = FieldSchemas.RawField.unionForWrite(wire, expected)
          val index = wire.getIndexNamed(selected.getFullName)
          if (index != null) align(wire.getTypes.get(index), expected)
          else if (optional(wire) || wire.getTypes.size() == 1 && !wire.isNullable)
            align(element(wire), expected)
          else throw new Avro4sConfigurationException(
            s"No matching branch for ${expected.getFullName} in Validated payload ${wire.getTypes}")
        // A pinned one-branch union can be written as a bare record. Align its fields
        // as for two records so nested enums use the Scala symbol order.
        case (RECORD, UNION) if writing && expected.getTypes.size() == 1 =>
          val branch = expected.getTypes.get(0)
          if (branch.getType == RECORD) align(wire, branch) else wire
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
