package com.sksamuel.avro4s.avroutils

import com.sksamuel.avro4s.schemas.Records
import org.apache.avro.Schema
import org.apache.avro.util.internal.Accessor

object AvroSchemaMerge {

  import scala.collection.JavaConverters._

  def apply(name: String, namespace: String, schemas: List[Schema]): Schema = {
    // should this also be converted to throw an Avro4sExcpeption?
    require(schemas.forall(_.getType == Schema.Type.RECORD), "Can only merge records")

    val doc = schemas.flatMap(x => Option(x.getDoc)).mkString("; ")

    val fields = schemas.flatMap(_.getFields.asScala).groupBy(_.name).map { case (name, fields) =>

      val doc = fields.flatMap(x => Option(x.doc)).mkString("; ")
      // defaultVal converts JSON to a JVM value using the first branch. This
      // loses later-branch defaults and reintroduces LongNodes and FloatNodes.
      val default = fields.find(_.hasDefaultValue).map(Accessor.defaultValue).orNull

      // if we have two schemas with the same type, then just keep the first one
      val union = {
        val schemas = fields
          .map(_.schema)
          .flatMap(schema => schema.getType match {
            case Schema.Type.UNION => schema.getTypes.asScala
            case _ => Seq(schema)
          })
          .filter(_.getType != Schema.Type.NULL)
          .groupBy(_.getType)
          .map(_._2.head)
          .toList
          .sortBy(_.getName)

        // Absent and explicit null defaults both keep null first.
        Schema.createUnion({
          if (default == null || default.isNull) {
            (Schema.create(Schema.Type.NULL) :: schemas).asJava
          } else {
            (schemas :+ Schema.create(Schema.Type.NULL)).asJava
          }
        })
      }

      val normalized = if (default == null) null else Records.normalizeNumbers(default.deepCopy())
      Accessor.createField(name, union, if (doc.isEmpty) null else doc, normalized, true, Schema.Field.Order.ASCENDING)
    }

    val schema = Schema.createRecord(name, if (doc.isEmpty) null else doc, namespace, false)
    schema.setFields(fields.toList.asJava)
    schema
  }
}
