package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder, GenericFallbackWriter, NamedDirectWriter}
import com.sksamuel.avro4s.avroutils.SchemaCopy
import magnolia1.CaseClass
import org.apache.avro.Schema
import org.apache.avro.io.{Encoder => AvroEncoder}

/**
  * Writes the fields of a case class in schema order. The generic value is an
  * ImmutableRecord of the same schema, so in a union it is the branch of `fullName`.
  *
  * `params(i)` reads the value of schema field `i` and `writers(i)` writes it. Both arrays
  * are filled once by `RecordEncoder.directWriter` and never changed, so one instance can
  * be shared between threads.
  *
  * Magnolia's `deref` returns the field as `Any`, so a primitive field is boxed here, as
  * on the generic path. Removing that box needs a macro that reads the field with its
  * static type.
  */
private[avro4s] final class RecordDirectWriter[T](fullName: String,
                                                  params: Array[CaseClass.Param[Encoder, T]],
                                                  writers: Array[DirectWriter[Any]])
  extends NamedDirectWriter[T](fullName) {

  override def write(value: T, out: AvroEncoder): Unit = {
    // Hot path: a plain loop, no iterator.
    var i = 0
    while (i < writers.length) {
      writers(i).write(params(i).deref(value), out)
      i += 1
    }
  }
}

private[avro4s] object TupleDirectWriters {

  /**
    * Prepares the direct writer of a TupleN. The generic path puts the elements into a
    * GenericData.Record by the names `_1`, `_2`, ..., and prepares elements in tuple
    * order using those names. Direct writing keeps that call order only when the schema
    * lists `_1` to `_n` in order, including mapped names. Other schemas keep the generic path and encode's
    * preparation errors (for example for a schema that is not a record). So does a user's
    * subclass of `builtIn`, see [[DirectWriter.onlyFor]].
    *
    * @param prepare prepares the element writers from the field schemas, in order.
    */
  def tuple[T](encoder: Encoder[T], builtIn: Class[?], arity: Int, schema: Schema)
              (prepare: IndexedSeq[Schema] => Array[DirectWriter[Any]]): DirectWriter[T] = {
    val isPlainTuple = schema.getType == Schema.Type.RECORD && schema.getFields.size == arity && {
      var i = 0
      while (i < arity && (schema.getFields.get(i) eq SchemaCopy.fieldFor(schema, s"_${i + 1}"))) i += 1
      i == arity
    }
    if (!isPlainTuple) new GenericFallbackWriter(encoder, schema)
    else DirectWriter.onlyFor(encoder, builtIn, schema) {
      val fieldSchemas = IndexedSeq.tabulate(arity)(i => schema.getFields.get(i).schema())
      new TupleDirectWriter[T](schema.getFullName, prepare(fieldSchemas))
    }
  }
}

/** Writes the elements of a TupleN as the fields `_1` to `_n`. The generic value is a GenericData.Record. */
private[avro4s] final class TupleDirectWriter[T](fullName: String, elements: Array[DirectWriter[Any]]) extends NamedDirectWriter[T](fullName) {
  override def write(value: T, out: AvroEncoder): Unit = {
    val product = value.asInstanceOf[Product]
    var i = 0
    while (i < elements.length) {
      elements(i).write(product.productElement(i), out)
      i += 1
    }
  }
}
