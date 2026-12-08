package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.encoders.FieldEncoder
import com.sksamuel.avro4s.typeutils.Annotations
import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder, Encoder, ImmutableRecord}
import org.apache.avro.Schema
import org.apache.avro.generic.IndexedRecord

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

  // Evaluated on each use, so a default such as UUID.randomUUID() is fresh for every record.
  private val defaultThunk: Option[() => Any] = param.evaluateDefault
  private val isOption = param.typeclass.isInstanceOf[OptionDecoder[?]]

  // A field absent from the prepared schema can only take its Scala default or None,
  // unless a record from another schema carries it.
  if (field == null && defaultThunk.isEmpty && !isOption)
    throw new Avro4sDecodingException(
      s"""Field "$fieldName" not found in schema $schema and it has no default value. """ +
        "To read data written with an older schema, supply the reader schema, for example " +
        "AvroInputStream.data[T].from(in).buildWithReaderSchema(AvroSchema[T])",
      fieldName)

  private val decoder: Any => Any =
    if (field == null) null else param.typeclass.asInstanceOf[Decoder[T]].decode(field.schema())

  private val nullable: Boolean = field != null && SchemaFieldDecoder.isNullable(field.schema())

  // For a field absent from the prepared schema: the decoder for the last field schema seen in a record.
  // One immutable pair, so a decoder shared across threads never sees a schema with another's decoder.
  @transient @volatile private var otherDecoder: (Schema, Any => Any) = null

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
    else if (decoder != null) tryDecode(decoder, record.get(schemaField.pos))
    else tryDecode(decoderFor(schemaField.schema()), record.get(schemaField.pos))
  }

  private def decoderFor(fieldSchema: Schema): Any => Any = {
    val cached = otherDecoder
    if (cached != null && (cached._1 eq fieldSchema)) cached._2
    else {
      val decode = param.typeclass.asInstanceOf[Decoder[T]].decode(fieldSchema)
      otherDecoder = (fieldSchema, decode)
      decode
    }
  }

  private def missingValue(recordSchema: Schema): Any = defaultThunk match {
    case Some(default) => default()
    case None if nullable => decoder.apply(null)
    // Test the position, not `field`: a reference here would keep the Schema.Field in this
    // decoder, and Schema.Field is not serializable.
    case None if fieldPosition == -1 && isOption => None
    case None =>
      throw new Avro4sDecodingException(
        s"""Field "$fieldName" is missing from record ${recordSchema.getFullName} and has no default value""",
        fieldName)
  }

  @inline
  def tryDecode(decode: Any => Any, value: Any): Any =
    try {
      decode.apply(value)
    } catch {
      case NonFatal(ex) => defaultThunk.fold(throw ex)(_())
    }

object SchemaFieldDecoder:
  private[decoders] def findField(schema: Schema, name: String, aliases: Seq[String]): Schema.Field =
    Option(schema.getField(name))
      .orElse(aliases.iterator.map(schema.getField).find(_ != null))
      .orNull

  private[decoders] def isNullable(schema: Schema): Boolean = schema.getType match {
    case Schema.Type.NULL => true
    case Schema.Type.UNION => schema.getTypes.asScala.exists(_.getType == Schema.Type.NULL)
    case _ => false
  }
