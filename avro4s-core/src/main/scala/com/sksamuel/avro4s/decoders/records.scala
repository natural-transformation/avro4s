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

  // Evaluated on each use, so a default such as UUID.randomUUID() is fresh for every record.
  // Lazy, because Magnolia runs the default once just to find out whether there is one. A default
  // can have side effects or fail, so it must not run before a record needs it.
  private lazy val defaultThunk: Option[() => Any] = param.evaluateDefault

  private val decoder: Any => Any = if (field == null) null else prepare(fieldSchema)

  private val nullable: Boolean = field != null && SchemaFieldDecoder.isNullable(fieldSchema)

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

  // The prepared decoder takes values of other schemas too, and finds enum symbols and nested
  // fields by name. Only the unit of a number is in the schema alone, for example the difference
  // between a timestamp in milliseconds and one in microseconds.
  private def prepareOther(other: Schema): Any => Any =
    if (fieldSchema == null) prepare(other)
    else if (SchemaFieldDecoder.unitsDiffer(other, fieldSchema)) prepare(SchemaFieldDecoder.withNullAs(fieldSchema, other))
    else decoder

  private def missingValue(recordSchema: Schema): Any = defaultThunk match {
    case Some(default) => default()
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
      case NonFatal(ex) => defaultThunk.fold(throw ex)(_())
    }

object SchemaFieldDecoder:
  // Enough for the versions of a schema that are in use at one time.
  private val MaxOtherDecoders = 8

  private[decoders] def findField(schema: Schema, name: String, aliases: Seq[String]): Schema.Field =
    Option(schema.getField(name))
      .orElse(aliases.iterator.map(schema.getField).find(_ != null))
      .orNull

  private[decoders] def isNullable(schema: Schema): Boolean = schema.getType match {
    case Schema.Type.NULL => true
    case Schema.Type.UNION => schema.getTypes.asScala.exists(_.getType == Schema.Type.NULL)
    case _ => false
  }

  /** The decoder stored for this schema instance, or null. */
  @tailrec private def find(decoders: List[(Schema, Any => Any)], schema: Schema): Any => Any = decoders match {
    case (known, decode) :: rest => if (known eq schema) decode else find(rest, schema)
    case Nil => null
  }

  // The branches of a schema without null: several for a union, otherwise one.
  private def notNull(schema: Schema): List[Schema] =
    if (schema.getType == Schema.Type.UNION) schema.getTypes.asScala.toList.filter(_.getType != Schema.Type.NULL)
    else List(schema)

  /**
    * True when both schemas give the numbers in a value a meaning, and not the same one: timestamps
    * in milliseconds and in microseconds, or decimals with different scales. Nested records are left
    * out, because their fields are compared when they are decoded.
    */
  private[decoders] def unitsDiffer(a: Schema, b: Schema): Boolean = (notNull(a), notNull(b)) match {
    case (List(x), List(y)) =>
      if (x.getType == Schema.Type.ARRAY && y.getType == Schema.Type.ARRAY) unitsDiffer(x.getElementType, y.getElementType)
      else if (x.getType == Schema.Type.MAP && y.getType == Schema.Type.MAP) unitsDiffer(x.getValueType, y.getValueType)
      else x.getLogicalType != null && y.getLogicalType != null &&
        (unit(x) != unit(y) || x.getObjectProp("scale") != y.getObjectProp("scale"))
    case _ => false
  }

  // A local timestamp has the unit of the other timestamp of its name.
  private def unit(schema: Schema): String = schema.getLogicalType.getName.stripPrefix("local-")

  /**
    * `schema` with a null branch if `model` has one, and without it otherwise. A decoder depends on
    * it: an Option needs the union, and other types reject it.
    */
  private[decoders] def withNullAs(model: Schema, schema: Schema): Schema =
    if (isNullable(model) == isNullable(schema)) schema
    else if (isNullable(model)) Schema.createUnion((Schema.create(Schema.Type.NULL) :: notNull(schema)).asJava)
    else notNull(schema) match {
      case List(single) => single
      case several => Schema.createUnion(several.asJava)
    }
