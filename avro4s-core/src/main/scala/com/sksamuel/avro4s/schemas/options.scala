package com.sksamuel.avro4s.schemas

import com.sksamuel.avro4s.encoders.DirectPreparation
import com.sksamuel.avro4s.SchemaFor
import org.apache.avro.{JsonProperties, Schema, SchemaBuilder}

trait OptionSchemas {

  given SchemaFor[None.type] = NoneSchemaFor

  given[T](using schemaFor: SchemaFor[T]): SchemaFor[Option[T]] = new SchemaFor[Option[T]] {
    override private[avro4s] def enumDefault(value: Option[T]): Option[com.sksamuel.avro4s.CustomUnionWithEnumDefault] =
      value.flatMap(schemaFor.enumDefault)

    override private[avro4s] def resolveDefault(value: Option[T], target: Schema): AnyRef = value match {
      case None => JsonProperties.NULL_VALUE
      case Some(item) =>
        // The enclosing option field can still put a record default first.
        schemaFor.convertedDefault(item, DirectPreparation.optionElementSchema(target))
    }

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
