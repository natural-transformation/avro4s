package com.sksamuel.avro4s.schemas

import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.{DefaultResolver, SchemaFor}
import org.apache.avro.Schema

trait EitherSchemas:
  given[A, B](using leftSchemaFor: SchemaFor[A], rightSchemaFor: SchemaFor[B]): SchemaFor[Either[A, B]] =
    new SchemaFor[Either[A, B]] :
      override def schema = SchemaHelper.createSafeUnion(leftSchemaFor.schema, rightSchemaFor.schema)

      override private[avro4s] def resolveDefault(value: Either[A, B], target: Schema): AnyRef =
        DefaultResolver.either(value, target)(leftSchemaFor.nestedDefault, rightSchemaFor.nestedDefault)
