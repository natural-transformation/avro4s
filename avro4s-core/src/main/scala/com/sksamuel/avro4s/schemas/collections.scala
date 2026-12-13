package com.sksamuel.avro4s.schemas

import com.sksamuel.avro4s.SchemaFor
import org.apache.avro.Schema
import scala.jdk.CollectionConverters.*

trait CollectionSchemas:

  // Schema.createArray gives the same schema as SchemaBuilder.array.items(_).
  // The builder also creates a name context with all primitive schemas on every call.
  private def buildIterableSchemaFor[C[X] <: Iterable[X], T](using schemaFor: SchemaFor[T]): SchemaFor[C[T]] =
    new SchemaFor[C[T]] {
      override def schema: Schema = Schema.createArray(schemaFor.schema)
      override private[avro4s] def resolveDefault(value: C[T], target: Schema): AnyRef =
        value.iterator.map(schemaFor.nestedDefault(_, target.getElementType)).toList.asJava
    }

  given[T](using schemaFor: SchemaFor[T]): SchemaFor[Array[T]] = new SchemaFor[Array[T]] :
    override def schema: Schema = Schema.createArray(schemaFor.schema)
    override private[avro4s] def resolveDefault(value: Array[T], target: Schema): AnyRef =
      value.iterator.map(schemaFor.nestedDefault(_, target.getElementType)).toList.asJava

  given[T](using schemaFor: SchemaFor[T]): SchemaFor[Seq[T]] = buildIterableSchemaFor[Seq, T]

  given[T](using SchemaFor[T]): SchemaFor[Set[T]] = buildIterableSchemaFor[Set, T]

  given[T](using SchemaFor[T]): SchemaFor[Vector[T]] = buildIterableSchemaFor[Vector, T]

  given[T](using schemaFor: SchemaFor[T]): SchemaFor[List[T]] = buildIterableSchemaFor[List, T]

  // Schema.createMap gives the same schema as SchemaBuilder.map().values(_), without the builder.
  given[V](using schemaFor: SchemaFor[V]): SchemaFor[Map[String, V]] =
    new SchemaFor[Map[String, V]] {
      override def schema: Schema = Schema.createMap(schemaFor.schema)
      override private[avro4s] def resolveDefault(value: Map[String, V], target: Schema): AnyRef = {
        val entries = new java.util.LinkedHashMap[String, AnyRef]()
        value.foreach { case (k, v) => entries.put(k, schemaFor.nestedDefault(v, target.getValueType)) }
        entries
      }
    }

