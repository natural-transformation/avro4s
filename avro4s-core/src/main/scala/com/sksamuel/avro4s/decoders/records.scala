package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.encoders.FieldEncoder
import com.sksamuel.avro4s.typeutils.Annotations
import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder, Encoder, ImmutableRecord}
import org.apache.avro.Schema
import org.apache.avro.generic.IndexedRecord

import scala.annotation.tailrec
import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal
import org.apache.avro.generic.GenericData

class RecordDecoder[T](ctx: magnolia1.CaseClass[Decoder, T]) extends Decoder[T] {

  override def decode(schema: Schema): Any => T = {
    val decoders: Array[FieldDecoder[T]] = ctx.params
      .map { param =>
        val annos = Annotations(param.annotations)
        if (annos.transient) new TransientFieldDecoder(param, annos.transientUseDefault)
        else new SchemaFieldDecoder(param, schema)
      }.toArray
    { t => decodeT(schema, decoders, t) }
  }

  private def decodeT(schema: Schema, decoders: Array[FieldDecoder[T]], value: Any): T = value match {
    case record: IndexedRecord =>
      // hot code path. Sacrificing functional programming to the gods of performance.
      val length = decoders.length
      val values = new Array[Any](length)
      var i = 0
      while (i < length) {
        values(i) = decoders(i).decode(record)
        i += 1
      }
      // The array overload avoids the Seq wrapper and ProductCaseClass's Seq.toArray copy.
      ctx.rawConstruct(values)
    case enumSymbol: GenericData.EnumSymbol =>
      ctx.rawConstruct(ctx.params)
    case _ =>
      throw new Avro4sDecodingException(
        s"This decoder can only handle IndexedRecords or its subtypes such as GenericRecord [was ${value.getClass}]",
        value)
  }
}

trait FieldDecoder[+T] extends Serializable {
  def decode(record: IndexedRecord): Any
}

/**
  * Fields marked with @AvroTransient are decoded as None by default.
  */
class TransientFieldDecoder[T](param: magnolia1.CaseClass.Param[Decoder, T], useDefault: Boolean) extends FieldDecoder[Nothing] {
  override def decode(record: IndexedRecord): Any =
    if (useDefault)
      param.default.getOrElse {
        throw new Avro4sDecodingException(
          s"""@AvroTransient(useDefault = true) requires field "${param.label}" to define a default value""",
          param.label)
      }
    else None
}

/**
  * Decodes normal fields based on the schema.
  *
  * The field is located in the prepared schema, and in each record's own schema when that differs,
  * by its name and then by its `@AvroAlias` aliases. A field that is absent takes the Scala default,
  * or null for a nullable field such as an Option; otherwise decoding fails with a message naming it.
  */
class SchemaFieldDecoder[T](param: magnolia1.CaseClass.Param[Decoder, T], schema: Schema) extends FieldDecoder[T] :
  require(schema.getType == Schema.Type.RECORD)

  private val annos = Annotations(param.annotations)
  private val fieldName = annos.name.getOrElse(param.label)
  private val field: Schema.Field = SchemaFieldDecoder.findField(schema, fieldName, annos.aliases)
  // names to try, in order, when a record's schema is not the prepared one
  private val names: Array[String] =
    (fieldName +: (annos.aliases ++ Option(field).toList.flatMap(_.aliases.asScala))).distinct.toArray
  private val fieldPosition = if (field == null) -1 else field.pos
  // the prepared schema of the field, or null when the prepared schema lacks it
  private val fieldSchema: Schema = if (field == null) null else field.schema

  // Runs the Scala default, if there is one. Evaluated on each use, so a default such as
  // UUID.randomUUID() is fresh for every record. A default can have side effects or fail, so it
  // runs only for a record that needs it. Whether there is one is not known before.
  private lazy val scalaDefault: () => Option[Any] = ScalaDefault.evaluator(param)

  private val decoder: Any => Any = if (field == null) null else prepare(fieldSchema)

  private val nullable: Boolean = field != null && FieldSchemas.isNullable(fieldSchema)

  // Decoders for this field in records with another schema than the prepared one: the last few field
  // schemas seen. An immutable list, so a decoder shared across threads never sees a schema with
  // another's decoder. Null at first, and after Java deserialization.
  @transient @volatile private var otherDecoders: List[(Schema, Any => Any)] = null

  private def prepare(fieldSchema: Schema): Any => Any = param.typeclass.asInstanceOf[Decoder[T]].decode(fieldSchema)

  override def decode(record: IndexedRecord): Any = {
    // testing schema based on reference equality, as value equality on schemas is probably more expensive to check
    // than using safe decoding.
    // A prepared decoder can be reused with records from different writer schemas.
    // Check each record rather than remembering the first record's field layout.
    if (record.getSchema() eq schema) {
      // known schema, use fast pre-computed position-based decoding
      fastDecodeFieldValue(record)
    } else {
      // use safe name-based decoding
      safeDecodeFieldValue(record)
    }
  }

  def fastDecodeFieldValue(record: IndexedRecord): Any =
    if (fieldPosition == -1) missingValue(schema) else tryDecode(decoder, record.get(fieldPosition))

  def safeDecodeFieldValue(record: IndexedRecord): Any = {
    val recordSchema = record.getSchema
    var schemaField: Schema.Field = null
    var i = 0
    while (schemaField == null && i < names.length) {
      schemaField = recordSchema.getField(names(i))
      i += 1
    }
    if (schemaField == null) missingValue(recordSchema)
    else tryDecode(decoderFor(schemaField.schema()), record.get(schemaField.pos))
  }

  private def decoderFor(other: Schema): Any => Any = {
    val known = if (otherDecoders == null) Nil else otherDecoders
    val found = SchemaFieldDecoder.find(known, other)
    if (found != null) found
    else {
      val decode = prepareOther(other)
      otherDecoders = ((other, decode) :: known).take(SchemaFieldDecoder.MaxOtherDecoders)
      decode
    }
  }

  // The prepared decoder takes values of other schemas too, and finds enum symbols and nested fields
  // by name. So it is kept, unless the schema itself says how to read the value: its unit, or its
  // type. A unit the decoder does not know is an error, because the value would be read wrong. For
  // another type there is the prepared decoder, which takes or rejects the value as it always did.
  private def prepareOther(other: Schema): Any => Any =
    if (fieldSchema == null) prepareNew(other)
    else if (FieldSchemas.unitsDiffer(other, fieldSchema)) prepare(FieldSchemas.withNullsOf(fieldSchema, other))
    else if (FieldSchemas.typesDiffer(other, fieldSchema))
      try prepare(FieldSchemas.withNullsOf(fieldSchema, other)) catch { case NonFatal(_) => decoder }
    else decoder

  // For a field that the record has and the prepared schema lacks. It can be optional here and
  // required there, or the other way round.
  private def prepareNew(other: Schema): Any => Any =
    if (param.typeclass.absentValue.isDefined) prepare(FieldSchemas.withNull(other))
    else
      try prepare(other)
      catch { case NonFatal(_) if FieldSchemas.isNullable(other) => prepare(FieldSchemas.withoutNull(other)) }

  private def missingValue(recordSchema: Schema): Any = scalaDefault() match {
    case Some(default) => default
    case None if nullable => decoder.apply(null)
    case None if fieldPosition == -1 => param.typeclass.absentValue.fold(throw missingField(recordSchema))(_())
    case None => throw missingField(recordSchema)
  }

  // The field is also absent from the prepared schema, when that is an older one. Then a reader schema helps.
  private def missingField(recordSchema: Schema): Avro4sDecodingException = {
    val hint =
      if (fieldPosition != -1) ""
      else ". To read data written with an older schema, supply the reader schema, for example " +
        "AvroInputStream.data[T].from(in).buildWithReaderSchema(AvroSchema[T])"
    new Avro4sDecodingException(
      s"""Field "$fieldName" is missing from record ${recordSchema.getFullName} and has no default value$hint""",
      fieldName)
  }

  @inline
  def tryDecode(decode: Any => Any, value: Any): Any =
    try {
      decode.apply(value)
    } catch {
      case NonFatal(ex) => scalaDefault().getOrElse(throw ex)
    }

object SchemaFieldDecoder:
  // Enough for the versions of a schema that are in use at one time.
  private val MaxOtherDecoders = 8

  private[decoders] def findField(schema: Schema, name: String, aliases: Seq[String]): Schema.Field =
    Option(schema.getField(name))
      .orElse(aliases.iterator.map(schema.getField).find(_ != null))
      .orNull

  /** The decoder stored for this schema instance, or null. */
  @tailrec private def find(decoders: List[(Schema, Any => Any)], schema: Schema): Any => Any = decoders match {
    case (known, decode) :: rest => if (known eq schema) decode else find(rest, schema)
    case Nil => null
  }
