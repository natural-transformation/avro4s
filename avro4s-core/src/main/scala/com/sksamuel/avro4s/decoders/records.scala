package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sConfigurationException, DecodingPolicy, StrictDecoding, UnfitEnumException}

import com.sksamuel.avro4s.avroutils.SchemaCopy
import com.sksamuel.avro4s.encoders.FieldEncoder
import com.sksamuel.avro4s.typeutils.Annotations
import com.sksamuel.avro4s.{Avro4sDecodingException, AvroNameable, AvroTransient, Decoder, DirectReader, Encoder, ImmutableRecord}
import org.apache.avro.Schema
import org.apache.avro.generic.IndexedRecord

import scala.annotation.tailrec
import scala.deriving.Mirror
import scala.jdk.CollectionConverters._
import scala.util.control.NonFatal
import org.apache.avro.generic.GenericData

object RecordDecoder {
  private[avro4s] def derived[T](ctx: magnolia1.CaseClass[Decoder, T], noneFlags: String): Decoder[T] =
    new RecordDecoder(ctx, noneFlags)
}

class RecordDecoder[T] private (ctx: magnolia1.CaseClass[Decoder, T], noneFlags: String) extends Decoder[T] {

  def this(ctx: magnolia1.CaseClass[Decoder, T]) = this(ctx, "")

  // The case class mirror Magnolia derived, or null when it is not available.
  // ctx already holds this same mirror, so keeping it here adds nothing new to serialize.
  private val mirror: Mirror.Product = RecordConstruction.mirrorOf(ctx)

  /** True when decoded values are built through the mirror rather than `ctx.rawConstruct`. */
  private[avro4s] def constructsThroughMirror: Boolean = mirror != null

  // Reads the fields straight into the constructor. See DirectRecords.
  // Each call prepares a new reader, like each call of decode prepares a new function:
  // nothing prepared is kept inside the decoder.
  // A user's subclass may override decode, so it falls back to a reader that calls decode.
  override def directReader(schema: Schema): DirectReader[T] = {
    val reader = if (getClass eq classOf[RecordDecoder[?]]) DirectRecords.reader(ctx, mirror, schema, noneFlags) else null
    if (reader != null) reader else super.directReader(schema)
  }

  private[avro4s] def projectedReader(writer: Schema, reader: Schema): DirectReader[T] =
    if (getClass eq classOf[RecordDecoder[?]]) DirectRecords.projection(ctx, mirror, writer, reader) else null

  override def decode(schema: Schema): Any => T = {
    val params = ctx.params
    // A plain loop fills the decoder array directly.
    // IArray.map(...).toArray would allocate a closure, a second array and copy into it.
    val decoders = new Array[FieldDecoder[T]](params.length)
    var i = 0
    while (i < params.length) {
      decoders(i) = fieldDecoder(params(i), schema)
      i += 1
    }
    { t => decodeT(schema, decoders, t) }
  }

  // Same choice as Annotations(param.annotations).transient, read straight from the IArray.
  // `find` with a non-capturing lambda allocates nothing when the field has no @AvroTransient.
  // For a field with other annotations, Annotations would build an instance, a Seq wrapper
  // and a partial function.
  private def fieldDecoder(param: magnolia1.CaseClass.Param[Decoder, T], schema: Schema): FieldDecoder[T] =
    param.annotations.find(_.isInstanceOf[AvroTransient]) match {
      case Some(transient: AvroTransient) => TransientFieldDecoder.prepare(param, transient.useDefault, noneFlags)
      case _ => new SchemaFieldDecoder(param, schema)
    }

  private def decodeT(schema: Schema, decoders: Array[FieldDecoder[T]], value: Any): T = value match {
    case record: IndexedRecord if mirror != null =>
      // hot code path. The mirror pulls each field straight from the record.
      // This skips the values array and the tuple that rawConstruct would build.
      mirror.fromProduct(new RecordFieldsProduct(record, decoders)).asInstanceOf[T]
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
    case enumSymbol: GenericData.EnumSymbol if ctx.params.isEmpty =>
      ctx.rawConstruct(Array.empty[Any])
    case enumSymbol: GenericData.EnumSymbol =>
      throw new Avro4sDecodingException(
        s"Cannot decode enum symbol $enumSymbol as ${ctx.typeInfo.full}: the class has constructor parameters", enumSymbol)
    case _ =>
      throw new Avro4sDecodingException(
        s"This decoder can only handle IndexedRecords or its subtypes such as GenericRecord [was ${value.getClass}]",
        value)
  }
}

/**
  * A required parameter cannot be supplied by the schema or the transient configuration.
  * The default of a field around it must not hide that.
  */
private[decoders] final class MissingFieldException(message: String, fieldName: String)
  extends Avro4sDecodingException(message, fieldName)

trait FieldDecoder[+T] extends Serializable {
  def decode(record: IndexedRecord): Any
}

/**
  * Fields marked with @AvroTransient are decoded as None by default.
  */
class TransientFieldDecoder[T](param: magnolia1.CaseClass.Param[Decoder, T], useDefault: Boolean) extends FieldDecoder[Nothing] {
  private lazy val default: () => Option[Any] = ScalaDefault.evaluator(param)

  override def decode(record: IndexedRecord): Any =
    if (useDefault)
      default().getOrElse {
        throw new MissingFieldException(
          s"""@AvroTransient(useDefault = true) requires field "${param.label}" to define a default value""",
          param.label)
      }
    else None
}

object TransientFieldDecoder {
  private[decoders] def prepare[T](param: magnolia1.CaseClass.Param[Decoder, T], useDefault: Boolean,
                                  noneFlags: String): FieldDecoder[Nothing] = {
    // A hand-built or previously compiled decoder has no flags. A field
    // declared as an abstract type parameter can also be unknown here.
    def acceptsNone =
      if (param.index >= noneFlags.length || noneFlags.charAt(param.index) == '?') param.typeclass.isOptionDecoder
      else noneFlags.charAt(param.index) == '1'

    if (useDefault || acceptsNone) new TransientFieldDecoder(param, useDefault)
    else new InvalidTransient(param.label)
  }

  // Fail at this parameter's turn, retaining only its label. A direct reader
  // must finish the datum, and an earlier conversion error takes precedence.
  private final class InvalidTransient(label: String) extends FieldDecoder[Nothing] {
    override def decode(record: IndexedRecord): Nothing =
      throw new MissingFieldException(
        s"""@AvroTransient field "$label" cannot receive None. """ +
          "Make it an Option or use @AvroTransient(useDefault = true) with a Scala default.", label)
  }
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

  // A lazy collection can invoke this prepared decoder after the outer call returns.
  private val policy = StrictDecoding.current

  private val fieldName = SchemaFieldDecoder.fieldName(param)
  private val field: Schema.Field = SchemaFieldDecoder.findField(schema, fieldName, param.annotations)
  // Other names to try, in order, in a record whose schema lacks the field name. Lazy, because some
  // callers prepare a decoder for every message, and few of them need these names.
  private lazy val otherNames: List[String] = {
    val prepared = SchemaFieldDecoder.findField(schema, fieldName, param.annotations)
    val mapped = Option(prepared).filter(f => SchemaCopy.originalName(f) == fieldName).map(_.name()).toList
    mapped ++ Annotations(param.annotations).aliases.toList ++ Option(prepared).toList.flatMap(_.aliases.asScala)
  }
  private val fieldPosition = if (field == null) -1 else field.pos
  // the prepared schema of the field, or null when the prepared schema lacks it
  private val fieldSchema: Schema = if (field == null) null else field.schema

  // Runs the Scala default, if there is one. Evaluated on each use, so a default such as
  // UUID.randomUUID() is fresh for every record. A default can have side effects or fail, so it
  // runs only for a record that needs it. Whether there is one is not known before.
  private lazy val scalaDefault: () => Option[Any] = ScalaDefault.evaluator(param)

  // Only initial preparation can change this. Keep the declared field
  // schema for missing values and the accepted schema for writer comparisons.
  private var readerSchema = fieldSchema
  private val decoder: Any => Any = if (field == null) null else prepare(fieldSchema)

  // True when only a value of another type can need another decoder than the prepared one.
  private val plain: Boolean = fieldSchema != null && FieldSchemas.isPlain(fieldSchema)

  // Decoders for this field in records with another schema than the prepared one: the last few field
  // schemas seen. An immutable list, so a decoder shared across threads never sees a schema with
  // another's decoder. Null at first, and after Java deserialization.
  @transient @volatile private var otherDecoders: List[(Schema, Any => Any)] = null

  // A value that is required here can have been optional in the data. Most decoders reject the union
  // with null that it then has, so they are prepared for the values that are not null.
  private def prepare(input: Schema): Any => Any = {
    val decoder = param.typeclass.asInstanceOf[Decoder[T]]
    try decoder.decode(input)
    catch { case NonFatal(ex) =>
      val required = FieldSchemas.withoutNulls(input)
      if (required == input) throw ex
      val read = try decoder.decode(required) catch { case NonFatal(_) => throw ex }
      if (input eq fieldSchema) readerSchema = required
      read
    }
  }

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
    if (fieldPosition == -1) missingValue(schema) else tryDecode(record.get(fieldPosition))

  def safeDecodeFieldValue(record: IndexedRecord): Any = {
    val recordSchema = record.getSchema
    val sameName = SchemaCopy.fieldFor(recordSchema, fieldName)
    val schemaField =
      if (sameName != null) sameName else otherNames.iterator.map(SchemaCopy.fieldFor(recordSchema, _)).find(_ != null).orNull
    if (schemaField == null) missingValue(recordSchema)
    else tryDecode(decoderFor(schemaField.schema()), record.get(schemaField.pos), schemaField.schema())
  }

  private def decoderFor(other: Schema): Any => Any =
    if (plain && other.getType == fieldSchema.getType) decoder
    else {
      val known = if (otherDecoders == null) Nil else otherDecoders
      val found = SchemaFieldDecoder.find(known, other)
      if (found != null) found
      else {
        // A lazy element can be forced after its strict scope ends, or a compatible
        // decoder can first see this writer under a strict caller. Cache our own policy.
        val decode = StrictDecoding.withPolicy(policy)(prepareOther(other))
        otherDecoders = ((other, decode) :: known).take(SchemaFieldDecoder.MaxOtherDecoders)
        decode
      }
    }

  // The prepared decoder takes values of other schemas too, and finds enum symbols and nested fields
  // by name. So it is kept, unless the schema itself says how to read the value: its unit, or its
  // type. A unit the decoder does not know is an error, because the value would be read wrong. For
  // another type there is the prepared decoder, which takes or rejects the value as it always did.
  private def prepareOther(other: Schema): Any => Any =
    if (fieldSchema == null) prepare(other)
    else {
      val raw = try FieldSchemas.RawField(other, readerSchema) catch {
        case ex: Avro4sConfigurationException => throw fieldError(ex.getMessage, ex)
      }
      if (raw.requiresWriterUnits) param.typeclass.decodeRaw(raw)
      else if (raw.schema eq readerSchema) decoder
      else try param.typeclass.decodeRaw(raw) catch {
        case ex: Avro4sConfigurationException if policy.rejects(ex) => throw ex
        case NonFatal(_) => decoder
      }
    }

  /** The value for a record whose schema does not have the field. */
  private[decoders] def missingValue(recordSchema: Schema): Any = scalaDefault() match {
    case Some(default) => default
    case None if fieldSchema != null && FieldSchemas.isNullable(fieldSchema) => decoder.apply(null)
    case None => param.typeclass.absentValue.fold(throw missingField(recordSchema))(_())
  }

  private def missingField(recordSchema: Schema): Avro4sDecodingException = {
    val message = s"""Field "$fieldName" is missing from record ${recordSchema.getFullName} and has no default value. """ +
      "To read such data, give the field a default value, make it an Option, or add @AvroAlias with its old name"
    if (fieldPosition == -1) new MissingFieldException(message, fieldName)
    else new Avro4sDecodingException(message, fieldName)
  }

  /** 5.3.0 API. With no Scala default, the prepared decoder receives null.
    * Normal record reads use missingValue to check whether the field is optional.
    */
  def defaultFieldValue: Any =
    if (fieldPosition == -1) missingValue(schema)
    else param.default.getOrElse(decoder(null))

  /** Decode with the function prepared for this field's own schema. */
  @inline
  def tryDecode(value: Any): Any =
    if (fieldPosition == -1) missingValue(schema) else tryDecode(decoder, value)

  @inline
  def tryDecode(decode: Any => Any, value: Any): Any =
    tryDecode(decode, value, fieldSchema)

  private def fieldError(message: String, cause: Throwable): Avro4sConfigurationException = {
    val error = new Avro4sConfigurationException(s"Field '$fieldName' in ${schema.getFullName}: $message")
    error.initCause(cause)
    error
  }

  private def tryDecode(decode: Any => Any, value: Any, written: Schema): Any =
    try {
      decode.apply(value)
    } catch {
      case ex: (MissingFieldException | UnfitEnumException) => throw ex
      case NonFatal(ex) =>
        if (policy.rejects(ex) || StrictDecoding.current.rejects(ex)) throw ex
        // A custom decoder may support more conversions than Avro. Only
        // classify a mismatch if the actual conversion failed.
        if ((policy == DecodingPolicy.RejectConfigurationErrors ||
          StrictDecoding.current == DecodingPolicy.RejectConfigurationErrors) &&
          fieldSchema != null && (written ne fieldSchema) && !FieldSchemas.mayRead(written, fieldSchema))
          throw fieldError(s"Cannot read writer type $written as $fieldSchema", ex)
        scalaDefault().getOrElse(throw ex)
    }

object SchemaFieldDecoder:
  // Enough for the versions of a schema that are in use at one time, and for the copies of a schema
  // that the clients of a schema registry in one JVM can have.
  private val MaxOtherDecoders = 32

  /** Same name as Annotations(param.annotations).name.getOrElse(param.label), without the wrappers. */
  private[decoders] def fieldName(param: magnolia1.CaseClass.Param[?, ?]): String =
    param.annotations.find(_.isInstanceOf[AvroNameable]) match {
      case Some(nameable: AvroNameable) => nameable.name
      case _ => param.label
    }

  private[decoders] def findField(schema: Schema, name: String, annotations: Seq[Any]): Schema.Field = {
    val field = SchemaCopy.fieldFor(schema, name)
    if (field != null) field
    else Annotations(annotations).aliases.iterator.map(SchemaCopy.fieldFor(schema, _)).find(_ != null).orNull
  }

  /** The decoder stored for this schema instance, or null. */
  @tailrec private def find(decoders: List[(Schema, Any => Any)], schema: Schema): Any => Any = decoders match {
    case (known, decode) :: rest => if (known eq schema) decode else find(rest, schema)
    case Nil => null
  }
