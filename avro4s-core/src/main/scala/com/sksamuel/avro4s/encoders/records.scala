package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.avroutils.SchemaCopy
import com.sksamuel.avro4s.typeutils.{Annotations, Names}
import com.sksamuel.avro4s.{Avro4sConfigurationException, DirectWriter, Encoder, ImmutableRecord, SchemaFor}
import magnolia1.CaseClass
import org.apache.avro.Schema

import scala.collection.immutable.ArraySeq
import scala.collection.mutable
import scala.jdk.CollectionConverters._
import scala.reflect.ClassTag

class RecordEncoder[T](ctx: magnolia1.CaseClass[Encoder, T]) extends Encoder[T] {

  // The Avro field name of each case class parameter, in constructor order.
  // A name depends only on the parameter's annotations, never on the schema.
  // So it is computed once per encoder, not once per field on every encode(schema):
  // each lookup would build a new Annotations (and its Seq copies) per parameter.
  private val paramNames: Array[String] = Array.tabulate(ctx.params.length) { i =>
    val param = ctx.params(i)
    new Annotations(param.annotations).name.getOrElse(param.label)
  }

  def encode(schema: Schema): T => AnyRef = {
    // the order of the encoders comes from the schema
    val fields = schema.getFields
    val encoders = new Array[FieldEncoder[T]](fields.size)
    // A plain loop: preparation runs once per schema, and some applications prepare per message.
    var i = 0
    while (i < encoders.length) {
      val field = fields.get(i)
      encoders(i) = new FieldEncoder(findParam(field), field.schema())
      i += 1
    }
    // A plain function, and an object for each field. A class of its own with two arrays has been tried:
    // the JVM compiled it worse (a record of empty options took 23 ns and not 16).
    { t => encodeT(schema, encoders, t) }
  }

  private def encodeT(schema: Schema, encoders: Array[FieldEncoder[T]], t: T): ImmutableRecord = {
    // hot code path. Sacrificing functional programming to the gods of performance.
    val length = encoders.length
    val values = new Array[Any](length)
    var i = 0
    while (i < length) {
      // Magnolia's deref returns the field boxed. Primitive encoders return that same box.
      values(i) = encoders(i).encode(t)
      i += 1
    }
    // This fresh array is owned by the record and is never mutated after wrapping.
    ImmutableRecord(schema, ArraySeq.unsafeWrapArray(values))
  }

  /**
    * The direct twin of encode. It walks the schema fields in the same order, finds each
    * parameter with the same lookup and error, and prepares each field's encoder for the
    * field's schema, once, in that order. So preparation errors are encode's errors.
    */
  override def directWriter(schema: Schema): DirectWriter[T] =
    DirectWriter.onlyFor(this, classOf[RecordEncoder[?]], schema)(recordWriter(schema))

  private def recordWriter(schema: Schema): DirectWriter[T] = {
    val fields = schema.getFields
    val params = new Array[CaseClass.Param[Encoder, T]](fields.size)
    val writers = new Array[DirectWriter[Any]](fields.size)
    var i = 0
    while (i < params.length) {
      val field = fields.get(i)
      val param = findParam(field)
      params(i) = param
      writers(i) = param.typeclass.directWriter(field.schema()).asInstanceOf[DirectWriter[Any]]
      i += 1
    }
    new RecordDirectWriter(schema.getFullName, params, writers)
  }

  /**
    * Finds the matching param from the case class for the given avro [[Schema.Field]].
    * When several parameters map to the same name, the first one wins, as before.
    */
  private def findParam(field: Schema.Field): CaseClass.Param[Encoder, T] = {
    val original = SchemaCopy.originalName(field)
    val mapped = if (original == null) -1 else paramNames.indexOf(original)
    val index = if (mapped >= 0) mapped else paramNames.indexOf(field.name())
    if (index < 0)
      throw new Avro4sConfigurationException(s"Unable to find case class parameter for field ${field.name()}")
    ctx.params(index)
  }
}

class FieldEncoder[T](param: magnolia1.CaseClass.Param[Encoder, T], schema: Schema) extends Serializable :

  private val encode = param.typeclass.encode(schema)

  def encode(record: T): Any = {
    val value = param.deref(record)
    encode.apply(value)
  }

//  // using inner class here to be able to reference param.PType below, and keep the type relation intact in
//  // the apply() method below.
//  class ValueEncoder(encoder: Encoder[param.PType], val fieldName: String) extends Serializable {
//    def encodeFieldValue(value: T): AnyRef = encoder.encode(param.dereference(value))
//  }

//  // using the apply method here to create a ValueEncoder while keeping the types consistent and making sure to
//  // not accidentally capture non-serializable objects as class parameters that are only needed for creating the encoder.
//  def apply(env: DefinitionEnvironment[Encoder],
//            update: SchemaUpdate,
//            record: Schema,
//            ctx: CaseClass[Encoder, T],
//            fieldMapper: FieldMapper): (Field, ValueEncoder) = {
