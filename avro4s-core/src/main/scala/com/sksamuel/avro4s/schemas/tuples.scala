package com.sksamuel.avro4s.schemas

import com.sksamuel.avro4s.{CustomUnionDefault, SchemaFor}
import com.sksamuel.avro4s.avroutils.SchemaCopy
import org.apache.avro.{AvroTypeException, Schema}

trait TupleSchemas:

  private def tuple[T <: Product](elements: SchemaFor[?]*): SchemaFor[T] = new SchemaFor[T] {
    override def schema: Schema = {
      val fields = new java.util.ArrayList[Schema.Field](elements.size)
      elements.indices.foreach(i => fields.add(new Schema.Field(s"_${i + 1}", elements(i).schema)))
      Schema.createRecord(s"Tuple${elements.size}", null, "scala", false, fields)
    }

    override private[avro4s] def resolveDefault(value: T, target: Schema): AnyRef = {
      // Specialized tuples have JVM names such as Tuple2$mcII$sp. Use the
      // Avro name and the same element converters that built each field.
      val entries = new java.util.LinkedHashMap[String, Any]()
      elements.indices.foreach { i =>
        val name = s"_${i + 1}"
        val element = elements(i).asInstanceOf[SchemaFor[Any]]
        val field = SchemaCopy.fieldFor(target, name)
        if (field == null) throw new AvroTypeException(s"No field '$name' in default for ${target.getFullName}")
        entries.put(field.name(), element.nestedDefault(value.productElement(i), field.schema()))
      }
      CustomUnionDefault(target.getFullName, entries)
    }
  }

  given [A, B](using a: SchemaFor[A], b: SchemaFor[B]): SchemaFor[Tuple2[A, B]] =
    tuple(a, b)

  given [A, B, C](using a: SchemaFor[A], b: SchemaFor[B], c: SchemaFor[C]): SchemaFor[Tuple3[A, B, C]] =
    tuple(a, b, c)

  given [A, B, C, D](using a: SchemaFor[A], b: SchemaFor[B], c: SchemaFor[C], d: SchemaFor[D]): SchemaFor[Tuple4[A, B, C, D]] =
    tuple(a, b, c, d)

  given [A, B, C, D, E](using a: SchemaFor[A], b: SchemaFor[B], c: SchemaFor[C], d: SchemaFor[D], e: SchemaFor[E]): SchemaFor[Tuple5[A, B, C, D, E]] =
    tuple(a, b, c, d, e)

  given [A, B, C, D, E, F](using a: SchemaFor[A], b: SchemaFor[B], c: SchemaFor[C], d: SchemaFor[D], e: SchemaFor[E], f: SchemaFor[F]): SchemaFor[Tuple6[A, B, C, D, E, F]] =
    tuple(a, b, c, d, e, f)
