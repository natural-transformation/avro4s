package com.sksamuel.avro4s.cats

import com.sksamuel.avro4s.avroutils.SchemaCopy
import com.sksamuel.avro4s.decoders.FieldSchemas
import org.apache.avro.Schema
import org.apache.avro.Schema.Type.*

import java.util.IdentityHashMap
import scala.jdk.CollectionConverters.*

private[cats] object ValidatedPayload {
  /**
    * Avro writes wrapper payloads by record position but selects a union or enum
    * index by name. Keep the supplied fields and logical types. The Scala codecs
    * need the derived order to emit the same symbol and branch names as 5.4.0.
    * The original supplied schema remains the wire schema.
    */
  def codecSchema(supplied: Schema, derived: Schema, writing: Boolean): Schema = {
    if (supplied == derived) return supplied
    val records = new IdentityHashMap[Schema, Schema]()

    def align(wire: Schema, expected: Schema): Schema = {
      if (wire eq expected) return wire
      def withProps(copy: Schema): Schema = {
        copy.addAllProps(wire)
        copy
      }

      (wire.getType, expected.getType) match {
        case (RECORD, RECORD) =>
          val seen = records.get(wire)
          if (seen != null) return seen
          val record = Schema.createRecord(wire.getName, wire.getDoc, wire.getNamespace, wire.isError)
          records.put(wire, record)
          wire.getAliases.asScala.foreach(record.addAlias(_, ""))
          record.setFields(wire.getFields.asScala.map { field =>
            val original = Option(SchemaCopy.originalName(field)).getOrElse(field.name())
            val child = SchemaCopy.fieldFor(expected, original)
            new Schema.Field(field, if (child == null) field.schema() else align(field.schema(), child.schema()))
          }.asJava)
          withProps(record)
        case (ARRAY, ARRAY) =>
          withProps(Schema.createArray(align(wire.getElementType, expected.getElementType)))
        case (MAP, MAP) =>
          withProps(Schema.createMap(align(wire.getValueType, expected.getValueType)))
        case (UNION, UNION) =>
          val ordered = if (writing) FieldSchemas.RawField(wire, expected).schema else expected
          val branches = ordered.getTypes.asScala.map { branch =>
            val index = wire.getIndexNamed(branch.getFullName)
            if (index == null) branch else align(wire.getTypes.get(index), branch)
          }
          withProps(Schema.createUnion(branches.asJava))
        // On reads decodeRaw still needs both original units, including
        // those of a branch whose codec is incompatible with the writer.
        case _ if !writing => expected
        case (ENUM, ENUM) => expected
        case (a, b) if a == b && wire.getProp("logicalType") == null && expected.getProp("logicalType") != null =>
          expected
        case _ => wire
      }
    }

    align(supplied, derived)
  }
}
