package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.avroutils.DecimalBytes
import com.sksamuel.avro4s.{Avro4sConfigurationException, DirectWriter, Encoder, GenericFallbackWriter, PreparedEncodeFunction}
import org.apache.avro.LogicalTypes.Decimal
import org.apache.avro.generic.GenericData
import org.apache.avro.{Conversions, Schema}

import java.nio.ByteBuffer

trait BigDecimalEncoders:
  given Encoder[BigDecimal] = new Encoder[BigDecimal] :
    override def encode(schema: Schema): BigDecimal => AnyRef = {
      schema.getType match {
        case Schema.Type.BYTES => BigDecimalBytesEncoder.encode(schema)
        case Schema.Type.STRING => BigDecimalStringEncoder.encode(schema)
        case Schema.Type.FIXED => BigDecimalFixedEncoder.encode(schema)
        case t =>
          throw new Avro4sConfigurationException(
            s"Unable to create Encoder with schema type $t, only bytes, fixed, and string supported")
      }
    }

    override def directWriter(schema: Schema): DirectWriter[BigDecimal] = {
      schema.getType match {
        case Schema.Type.BYTES => BigDecimalBytesEncoder.directWriter(schema)
        case Schema.Type.STRING => BigDecimalStringEncoder.directWriter(schema)
        case Schema.Type.FIXED => BigDecimalFixedEncoder.directWriter(schema)
        case t =>
          throw new Avro4sConfigurationException(
            s"Unable to create Encoder with schema type $t, only bytes, fixed, and string supported")
      }
    }

private object BigDecimalEncoders {

  /**
    * The number of digits up to which a decimal of this logical type takes the fast path.
    *
    * A schema without a decimal logical type gives null here. Its encoder must still
    * prepare, because a record whose optional decimal is None can be encoded with it. It
    * fails at its first decimal, when it reads the scale, so no value sees the -1.
    */
  def fastPrecision(logical: Decimal): Int =
    if (logical == null) -1 else math.min(logical.getPrecision, DecimalBytes.MaxLongPrecision)
}

/**
  * An [[Encoder]] for [[BigDecimal]] that encodes as byte arrays.
  */
object BigDecimalBytesEncoder extends Encoder[BigDecimal] {

  override def encode(schema: Schema): BigDecimal => AnyRef = {
    require(schema.getType == Schema.Type.BYTES)

    val logical = schema.getLogicalType.asInstanceOf[Decimal]
    val converter = new Conversions.DecimalConversion()
    val rm = java.math.RoundingMode.HALF_UP

    // Decimals whose unscaled value fits in a Long are written from a Long.
    // setScale already gives the schema's scale, so the only check left in Avro's
    // converter is the precision check. The fast path only runs when it would pass.
    // Every other value goes through the converter, which keeps its exceptions.
    val fastPrecision = BigDecimalEncoders.fastPrecision(logical)

    new PreparedEncodeFunction[BigDecimal](this, schema, value => {
      val scaled = value.underlying().setScale(logical.getScale, rm)
      if (scaled.precision() <= fastPrecision)
        ByteBuffer.wrap(DecimalBytes.toByteArray(DecimalBytes.unscaledLong(scaled)))
      else
        converter.toBytes(scaled, schema, logical)
    })
  }

  // The same fast path as encode, written straight to the encoder. Every other value
  // takes encode's own function, so rounding, validation and errors are the same.
  // Without a decimal logical type the generic path gives its error at the first value.
  override def directWriter(schema: Schema): DirectWriter[BigDecimal] = {
    val encodeFn = encode(schema)
    val logical = schema.getLogicalType.asInstanceOf[Decimal]
    if (logical == null) new GenericFallbackWriter(this, schema)
    else new DecimalBytesDirectWriter(encodeFn, logical.getScale, BigDecimalEncoders.fastPrecision(logical))
  }
}

/**
  * An [[Encoder]] for [[BigDecimal]] that encodes as Strings.
  */
object BigDecimalStringEncoder extends Encoder[BigDecimal] {

  override def encode(schema: Schema): BigDecimal => AnyRef = {
    require(schema.getType == Schema.Type.STRING)

    val logical = schema.getLogicalType.asInstanceOf[Decimal]
    val converter = new Conversions.DecimalConversion()
    val encode = Encoder[String].contramap[BigDecimal](_.toString).encode(schema)

    { value => encode(value) }
  }

  override def directWriter(schema: Schema): DirectWriter[BigDecimal] = {
    // encode validates the schema with the generic path's errors.
    encode(schema)
    Encoder[String].contramap[BigDecimal](_.toString).directWriter(schema)
  }
}

/**
  * An [[Encoder]] for [[BigDecimal]] that encodes as fixed size byte arrays.
  */
object BigDecimalFixedEncoder extends Encoder[BigDecimal] {

  override def encode(schema: Schema): BigDecimal => AnyRef = {
    require(schema.getType == Schema.Type.FIXED)

    val logical = schema.getLogicalType.asInstanceOf[Decimal]
    val converter = new Conversions.DecimalConversion()
    val rm = java.math.RoundingMode.HALF_UP

    val fixedSize = schema.getFixedSize
    // Same idea as BigDecimalBytesEncoder. Avro's converter pads the shortest two's
    // complement bytes with the sign byte up to the fixed size. Writing the lowest
    // fixedSize bytes of the sign extended Long gives exactly those bytes. When the
    // value needs more bytes than the fixed size, the converter runs and throws as before.
    val fastPrecision = BigDecimalEncoders.fastPrecision(logical)

    new PreparedEncodeFunction[BigDecimal](this, schema, value => {
      val scaled = value.underlying().setScale(logical.getScale, rm)
      if (scaled.precision() <= fastPrecision) {
        val unscaled = DecimalBytes.unscaledLong(scaled)
        if (DecimalBytes.byteLength(unscaled) <= fixedSize) {
          val bytes = new Array[Byte](fixedSize)
          DecimalBytes.writeBigEndian(unscaled, bytes, 0, fixedSize)
          new GenericData.Fixed(schema, bytes)
        } else converter.toFixed(scaled, schema, logical)
      } else converter.toFixed(scaled, schema, logical)
    })
  }

  // The same fast path as encode, written straight to the encoder. Every other value
  // takes encode's own function, so rounding, validation and errors are the same.
  // Without a decimal logical type the generic path gives its error at the first value.
  override def directWriter(schema: Schema): DirectWriter[BigDecimal] = {
    val encodeFn = encode(schema)
    val logical = schema.getLogicalType.asInstanceOf[Decimal]
    if (logical == null) new GenericFallbackWriter(this, schema)
    else new DecimalFixedDirectWriter(encodeFn, schema, logical.getScale, BigDecimalEncoders.fastPrecision(logical))
  }
}
