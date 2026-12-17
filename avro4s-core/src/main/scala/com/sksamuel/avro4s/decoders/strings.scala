package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.avroutils.{ByteBufferHelper, UuidText}
import com.sksamuel.avro4s.{Avro4sConfigurationException, Avro4sDecodingException, Decoder, DirectReader, Encoder}
import org.apache.avro.generic.{GenericData, GenericFixed}
import org.apache.avro.util.Utf8
import org.apache.avro.Schema

import java.nio.ByteBuffer
import java.util.UUID

trait StringDecoders:
  given Decoder[String] = StringDecoder
  given Decoder[Utf8] = UTF8Decoder
  given Decoder[CharSequence] = CharSequenceDecoder
  given Decoder[UUID] = UUIDDecoder

private[decoders] object DirectStrings:
  /**
    * True when the generic path reads this schema as a fresh Utf8.
    * With `avro.java.string = String` it reads a java.lang.String instead.
    * Mirrors `FastReaderBuilder.createStringReader` (Avro 1.12.2).
    */
  def readsFreshUtf8(schema: Schema): Boolean =
    DirectReader.isPlain(schema, Schema.Type.STRING) &&
      GenericData.StringType.String.name != schema.getProp(GenericData.STRING_PROP)

  /**
    * Reads a STRING datum as a String. The generic path builds a Utf8 and then its String.
    * `BinaryDecoder.readString()` decodes through the decoder's own scratch Utf8, so only
    * the String is allocated. The text is the same: both decode the bytes as UTF-8.
    * That scratch Utf8 grows and never shrinks, so an open stream keeps the bytes of its longest text.
    */
  val stringReader: DirectReader[String] = DirectReader.of(_.readString())

  /** Reads a STRING datum as a fresh Utf8, as the generic path does. Shared: it holds no state. */
  val utf8Reader: DirectReader[Utf8] = DirectReader.of(_.readString(null))

/**
  * A [[Decoder]] for UUIDs. It accepts every input that [[StringDecoder]] accepts.
  *
  * A [[Utf8]] in the canonical 36 character form is parsed from its bytes, so no
  * String is built. Any other Utf8 goes through `UUID.fromString(utf8.toString)`,
  * so lenient forms and malformed input behave exactly as they do there.
  */
object UUIDDecoder extends Decoder[UUID] :
  override private[avro4s] def unionDecoding = Encoder.UnionType.Text
  override def decode(schema: Schema): Any => UUID = {
    val decodeString = StringDecoder.decode(schema)
    { value =>
      value match {
        case utf8: Utf8 =>
          val uuid = UuidText.parseOrNull(utf8.getBytes, utf8.getByteLength)
          if (uuid != null) uuid else UUID.fromString(utf8.toString)
        case _ => UUID.fromString(decodeString(value))
      }
    }
  }

  // Reads the text as a String, then parses it. For the canonical form UUID.fromString
  // returns the same value as the Utf8 parser above, and every other text takes
  // UUID.fromString on both paths. The String is the only temporary object.
  override def directReader(schema: Schema): DirectReader[UUID] =
    if (DirectReader.isPlain(schema, Schema.Type.STRING)) DirectReader.mapped(DirectStrings.stringReader, UUID.fromString)
    else super.directReader(schema)

/**
  * A [[Decoder]] for Strings that pattern matches on the incoming type to decode.
  *
  * The schema is not used, meaning this decoder is forgiving of types that do not conform to
  * the schema, but are nevertheless useable.
  */
object StringDecoder extends Decoder[String] :
  override private[avro4s] def unionDecoding = Encoder.UnionType.Text

  // Arbitrary byte strings can represent UTF-8. Decimal bytes instead
  // represent an unscaled integer, even when they happen to be valid text.
  private[avro4s] def rawText[T](field: FieldSchemas.RawField, read: Any => T): Any => T =
    if (field.schema.getLogicalType.isInstanceOf[org.apache.avro.LogicalTypes.Decimal])
      _ => throw new Avro4sConfigurationException(s"Cannot read decimal ${field.schema} as text")
    else if (field.written.isUnion) {
      value => {
        val source = field.writerBranch(field.alternativeName(value))
        if (source != null && source.getLogicalType.isInstanceOf[org.apache.avro.LogicalTypes.Decimal])
          throw new Avro4sConfigurationException(s"Cannot read decimal $source as text")
        read(value)
      }
    } else read

  override def decode(schema: Schema): Any => String = { string =>
    string match {
      case utf8: Utf8 => utf8.toString
      case string: String => string
      case charseq: CharSequence => charseq.toString
      case b: Array[Byte] => new Utf8(b).toString
      case bytes: ByteBuffer => new Utf8(ByteBufferHelper.asArray(bytes)).toString
      case fixed: GenericFixed => new Utf8(fixed.bytes()).toString
      case null => throw new Avro4sDecodingException("Unsupported type null for StringDecoder", null)
      case _ => throw new Avro4sDecodingException(s"Unsupported type $string ${string.getClass} for StringDecoder", string)
    }
  }

  // A STRING datum is read straight into a String. BYTES and FIXED fall back.
  override def directReader(schema: Schema): DirectReader[String] =
    if (DirectReader.isPlain(schema, Schema.Type.STRING)) DirectStrings.stringReader
    else super.directReader(schema)

object CharSequenceDecoder extends Decoder[CharSequence]:
  override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => CharSequence =
    StringDecoder.rawText(field, decode(field.schema))

  override def decode(schema: Schema): Any => CharSequence = { string =>
    string match {
      case utf8: Utf8 => utf8
      case string: String => string
      case charseq: CharSequence => charseq
      case b: Array[Byte] => new Utf8(b)
      case bytes: ByteBuffer => new Utf8(ByteBufferHelper.asArray(bytes))
      case fixed: GenericFixed => new Utf8(fixed.bytes())
      case other =>
        val kind = if (other == null) "null" else other.getClass.getName
        throw new Avro4sDecodingException(s"Unsupported type $kind for CharSequenceDecoder", other)
    }
  }

  // The generic path returns its fresh Utf8 as it is. readString(null) also returns a fresh Utf8.
  override def directReader(schema: Schema): DirectReader[CharSequence] =
    // DirectReader is invariant; the shared Utf8 reader returns Utf8s, which are CharSequences.
    if (DirectStrings.readsFreshUtf8(schema)) DirectStrings.utf8Reader.asInstanceOf[DirectReader[CharSequence]]
    else super.directReader(schema)

/**
  * A [[Decoder]] for UTF8 that pattern matches on the incoming type to decode.
  *
  * The schema is not used, meaning this decoder is forgiving of types that do not conform to
  * the schema, but are nevertheless useable.
  */
object UTF8Decoder extends Decoder[Utf8] :
  override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => Utf8 =
    StringDecoder.rawText(field, decode(field.schema))

  override def decode(schema: Schema): Any => Utf8 = { string =>
    string match {
      case utf8: Utf8 => utf8
      case string: String => new Utf8(string)
      case b: Array[Byte] => new Utf8(b)
      case bytes: ByteBuffer => new Utf8(ByteBufferHelper.asArray(bytes))
      case fixed: GenericFixed => new Utf8(fixed.bytes())
      case other =>
        val kind = if (other == null) "null" else other.getClass.getName
        throw new Avro4sDecodingException(s"Unsupported type $kind for UTF8Decoder", other)
    }
  }

  // The generic path returns its fresh Utf8 as it is. readString(null) also returns a fresh Utf8.
  override def directReader(schema: Schema): DirectReader[Utf8] =
    if (DirectStrings.readsFreshUtf8(schema)) DirectStrings.utf8Reader
    else super.directReader(schema)

object StrictStringDecoder extends Decoder[String] :
  override def decode(schema: Schema): Any => String = schema.getType match {
    case Schema.Type.STRING => UTF8StringDecoder.decode(schema)
    case Schema.Type.BYTES => ByteStringDecoder.decode(schema)
    case Schema.Type.FIXED => GenericFixedStringDecoder.decode(schema)
    case _ => throw new Avro4sConfigurationException(s"Unsupported type for string schema: $schema")
  }

/**
  * A [[Decoder]] for Strings that decodes from avro's [[Utf8]]s.
  */
object UTF8StringDecoder extends Decoder[String] :
  override def decode(schema: Schema): Any => String = { input =>
    input match {
      case utf8: Utf8 => utf8.toString
    }
  }

/**
  * A [[Decoder]] for Strings that decodes from [[ByteBuffer]]s.
  */
object ByteStringDecoder extends Decoder[String] :
  override def decode(schema: Schema): Any => String = { input =>
    input match {
      case b: Array[Byte] => new Utf8(b).toString
      case bytes: ByteBuffer => new Utf8(ByteBufferHelper.asArray(bytes)).toString
    }
  }

/**
  * A [[Decoder]] for Strings that decodes from [[GenericFixed]]s.
  */
object GenericFixedStringDecoder extends Decoder[String] :
  override def decode(schema: Schema): Any => String = {
    require(schema.getType == Schema.Type.FIXED)
    { input =>
      input match {
        case fixed: GenericFixed => new Utf8(fixed.bytes()).toString
      }
    }
  }

/**
  * Opt-in removal of trailing NUL characters for FIXED string schemas only.
  * Fixed has no original text length: genuine trailing NULs are indistinguishable
  * from zero padding and are removed too. Other schema types retain StringDecoder behavior.
  */
object ZeroPaddedStringDecoder extends Decoder[String] {
  override def directReader(schema: Schema): DirectReader[String] =
    if (schema.getType == Schema.Type.FIXED) super.directReader(schema)
    else StringDecoder.directReader(schema)

  override def decode(schema: Schema): Any => String = {
    val decode = StringDecoder.decode(schema)
    if (schema.getType != Schema.Type.FIXED) decode
    else value => {
      val text = decode(value)
      var end = text.length
      while (end > 0 && text.charAt(end - 1) == 0) end -= 1
      if (end == text.length) text else text.substring(0, end)
    }
  }
}
