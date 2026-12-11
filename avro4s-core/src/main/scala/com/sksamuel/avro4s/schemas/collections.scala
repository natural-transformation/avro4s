package com.sksamuel.avro4s.schemas

import com.sksamuel.avro4s.{DefaultFieldMapper, FieldMapper, SchemaFor}
import org.apache.avro.{Schema, SchemaBuilder}

trait CollectionSchemas:

  // Schema.createArray gives the same schema as SchemaBuilder.array.items(_).
  // The builder also creates a name context with all primitive schemas on every call.
  private def buildIterableSchemaFor[C[X] <: Iterable[X], T](using schemaFor: SchemaFor[T]): SchemaFor[C[T]] =
    schemaFor.map(Schema.createArray(_))

  given[T](using schemaFor: SchemaFor[T]): SchemaFor[Array[T]] = new SchemaFor[Array[T]] :
    override def schema: Schema = Schema.createArray(schemaFor.schema)

  given[T](using schemaFor: SchemaFor[T]): SchemaFor[Seq[T]] = buildIterableSchemaFor[Seq, T]

  given[T](using SchemaFor[T]): SchemaFor[Set[T]] = buildIterableSchemaFor[Set, T]

  given[T](using SchemaFor[T]): SchemaFor[Vector[T]] = buildIterableSchemaFor[Vector, T]

  given[T](using schemaFor: SchemaFor[T]): SchemaFor[List[T]] = buildIterableSchemaFor[List, T]

  // Schema.createMap gives the same schema as SchemaBuilder.map().values(_), without the builder.
  given[V](using schemaFor: SchemaFor[V]): SchemaFor[Map[String, V]] =
    schemaFor.map(Schema.createMap(_))

