package com.sksamuel.avro4s

import java.nio.ByteBuffer

import com.sksamuel.avro4s.avroutils.DecimalBytes
import com.sksamuel.avro4s.avroutils.DecimalBytes.{fitsInLong, fromUnscaled}
import com.sksamuel.avro4s.decoders.FieldSchemas
import org.apache.avro.LogicalTypes.Decimal
import org.apache.avro.generic.GenericFixed
import org.apache.avro.{Conversions, Schema, SchemaBuilder}

import scala.math.BigDecimal.RoundingMode
import scala.math.BigDecimal.RoundingMode.RoundingMode

trait BigDecimalDecoders:
  given Decoder[BigDecimal] = new Decoder[BigDecimal] :
    override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => BigDecimal = {
      val read = decode(field.schema)
      val writer = field.written
      if (writer.isUnion && writer.getIndexNamed("string") != null && field.schema.getLogicalType.isInstanceOf[Decimal]) {
        val text = BigDecimalStringDecoder.decode(writer.getTypes.get(writer.getIndexNamed("string")))
        {
          case value: CharSequence => text(value)
          case value => read(value)
        }
      } else read
    }

    override def decode(schema: Schema): Any => BigDecimal = {
      schema.getType match {
        case Schema.Type.BYTES => BigDecimalBytesDecoder.decode(schema)
        case Schema.Type.STRING => BigDecimalStringDecoder.decode(schema)
        case Schema.Type.FIXED => BigDecimalFixedDecoder.decode(schema)
        case t =>
          throw new Avro4sConfigurationException(
            s"Unable to create Decoder with schema type $t, only bytes, fixed, and string supported")
      }
    }

    // Same dispatch as decode. Other schema types fall back, so they fail as before.
    override def directReader(schema: Schema): DirectReader[BigDecimal] =
      schema.getType match {
        case Schema.Type.BYTES => BigDecimalBytesDecoder.directReader(schema)
        case Schema.Type.STRING => BigDecimalStringDecoder.directReader(schema)
        case Schema.Type.FIXED => BigDecimalFixedDecoder.directReader(schema)
        case _ => super.directReader(schema)
      }

object BigDecimalBytesDecoder extends Decoder[BigDecimal] {
  override def decode(schema: Schema): Any => BigDecimal = {
    require(schema.getType == Schema.Type.BYTES)

    val logical = schema.getLogicalType match {
      case decimal: Decimal => decimal
      case _ => return DirectDecimals.missingScale(schema)
    }
    val converter = new Conversions.DecimalConversion()

    new PreparedDecodeFunction[BigDecimal](this, schema, value => {
      value match {
        // Up to 8 bytes fit in a Long. Reading them directly skips the copied array
        // and the BigInteger that Avro's converter builds. The buffer's position does
        // not move, as with the converter. Empty or longer inputs use the converter.
        case bb: ByteBuffer if fitsInLong(bb.remaining) =>
          fromUnscaled(DecimalBytes.readLong(bb, bb.position, bb.remaining), logical.getScale)
        case bb: ByteBuffer => converter.fromBytes(bb, schema, logical)
        case bytes: Array[Byte] if fitsInLong(bytes.length) =>
          fromUnscaled(DecimalBytes.readLong(bytes, 0, bytes.length), logical.getScale)
        case bytes: Array[Byte] => converter.fromBytes(ByteBuffer.wrap(bytes), schema, logical)
        case _ => throw new Avro4sDecodingException(s"Unable to decode '$value' to BigDecimal via ByteBuffer", value)
      }
    })
  }

  /**
    * A BYTES decimal is a ByteBuffer on the generic path. This reads its bytes into one
    * array, without the ByteBuffer, and converts them as decode does. Other shapes fall back.
    */
  override def directReader(schema: Schema): DirectReader[BigDecimal] =
    schema.getLogicalType match {
      case decimal: Decimal if DirectReader.isPlain(schema, Schema.Type.BYTES) =>
        val scale = decimal.getScale
        DirectReader.of { in =>
          val bytes = GenericValueReader.readByteArray(in)
          DirectReader.guard(DirectDecimals.fromBytes(bytes, scale))
        }
      case _ => super.directReader(schema)
    }
}

/** The conversions of the decimal decoders, on a byte array that is read directly. */
private object DirectDecimals {

  // A nullable decimal or an unselected union alternative needs no scale.
  // Report the configuration error only when there is a decimal to convert.
  def missingScale(schema: Schema): Any => BigDecimal = _ =>
    throw new Avro4sConfigurationException(s"Cannot decode a decimal without a decimal logical type on $schema")

  /**
    * The same value as decode: up to 8 bytes through DecimalBytes, as decode's fast path.
    * Longer or empty arrays as Avro's DecimalConversion does it, `new BigDecimal(new BigInteger(bytes), scale)`
    * (mirrors `Conversions.DecimalConversion.fromBytes` and `fromFixed` in Avro 1.12.2).
    * An empty array fails in BigInteger, with the same exception as on the generic path.
    */
  def fromBytes(bytes: Array[Byte], scale: Int): BigDecimal =
    if (fitsInLong(bytes.length)) fromUnscaled(DecimalBytes.readLong(bytes, 0, bytes.length), scale)
    else {
      val value: java.math.BigDecimal = new java.math.BigDecimal(new java.math.BigInteger(bytes), scale)
      value: BigDecimal
    }
}


object BigDecimalStringDecoder extends Decoder[BigDecimal] {
  override def decode(schema: Schema): Any => BigDecimal = {
    val decode = Decoder[String].decode(schema)
    { value => BigDecimal(decode(value)) }
  }

  // Reads the String directly, then parses it as decode does.
  override def directReader(schema: Schema): DirectReader[BigDecimal] =
    DirectReader.mapped(Decoder[String].directReader(schema), (string: String) => BigDecimal(string))
}

object BigDecimalFixedDecoder extends Decoder[BigDecimal] {
  override def decode(schema: Schema): Any => BigDecimal = {
    require(schema.getType == Schema.Type.FIXED)

    val logical = schema.getLogicalType match {
      case decimal: Decimal => decimal
      case _ => return DirectDecimals.missingScale(schema)
    }
    val converter = new Conversions.DecimalConversion()

    new PreparedDecodeFunction[BigDecimal](this, schema, value => {
      value match {
        // Same fast path as BigDecimalBytesDecoder, for fixed sizes up to 8 bytes.
        case f: GenericFixed =>
          val bytes = f.bytes()
          if (fitsInLong(bytes.length)) fromUnscaled(DecimalBytes.readLong(bytes, 0, bytes.length), logical.getScale)
          else converter.fromFixed(f, schema, logical)
        case _ => throw new Avro4sDecodingException(s"Unable to decode $value to BigDecimal via GenericFixed", value)
      }
    })
  }

  /**
    * A FIXED decimal is a GenericData.Fixed on the generic path. This reads its bytes into
    * one array, without the wrapper, and converts them as decode does. Other shapes fall back.
    */
  override def directReader(schema: Schema): DirectReader[BigDecimal] =
    schema.getLogicalType match {
      case decimal: Decimal if DirectReader.isPlain(schema, Schema.Type.FIXED) =>
        val scale = decimal.getScale
        val size = schema.getFixedSize
        DirectReader.of { in =>
          val bytes = new Array[Byte](size)
          in.readFixed(bytes, 0, size)
          DirectReader.guard(DirectDecimals.fromBytes(bytes, scale))
        }
      case _ => super.directReader(schema)
    }

}


