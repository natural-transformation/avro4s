package com.sksamuel.avro4s.schemas

import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.{Avro4sException, FieldMapper, SchemaFor}
import org.apache.avro.{Schema, SchemaBuilder}

trait OptionSchemas {

  given SchemaFor[None.type] = NoneSchemaFor

  given[T](using schemaFor: SchemaFor[T]): SchemaFor[Option[T]] = new SchemaFor[Option[T]] {
    override private[avro4s] def enumDefault(value: Option[T]): Option[com.sksamuel.avro4s.CustomUnionWithEnumDefault] =
      value.flatMap(schemaFor.enumDefault)

    override def schema: Schema = {
      val rhs: Schema = schemaFor.schema
      if (rhs.isUnion)
        val withNullFirst = new java.util.ArrayList[Schema](rhs.getTypes)
        withNullFirst.add(0, Schema.create(Schema.Type.NULL))
        Schema.createUnion(withNullFirst)
      else
        Schema.createUnion(Schema.create(Schema.Type.NULL), rhs)
    }
  }
}

object NoneSchemaFor extends SchemaFor[None.type] :
  private val s = SchemaBuilder.builder.nullType
  override def schema: Schema = s
