package com.sksamuel.avro4s.avroutils

import java.math.{BigDecimal => JBigDecimal}
import java.nio.ByteBuffer

/**
  * Allocation-light helpers for Avro decimals whose unscaled value fits in a Long.
  *
  * Avro's `DecimalConversion` goes through `BigInteger` in both directions: encoding turns
  * one into bytes, and decoding copies the bytes into a new array before it builds one. For
  * decimals of at most 18 digits the unscaled value fits in a Long, and these helpers
  * produce the same bytes and the same values from a Long.
  *
  * Callers use the Avro converter for every other case, so its behaviour and its
  * exceptions stay as they are.
  */
private[avro4s] object DecimalBytes {

  /** Any decimal with at most this many digits has an unscaled value that fits in a Long. */
  val MaxLongPrecision = 18

  /**
    * The unscaled value of a decimal with at most [[MaxLongPrecision]] digits.
    *
    * `unscaledValue()` returns the BigInteger the decimal was built from, or a new one
    * when the decimal holds its value in a long. Avro's conversion starts with the same
    * call, so this never allocates more than that. The generic path uses it.
    */
  def unscaledLong(value: JBigDecimal): Long = value.unscaledValue.longValue

  /**
    * The same value, for the direct writers, which allocate nothing else.
    *
    * `movePointRight(scale)` keeps the unscaled value and sets the scale to zero, and
    * `longValue()` of a scale zero decimal returns that value. The temporary decimal does
    * not escape, so the JIT can usually remove it. When it does not, its 40 bytes are still
    * less than the BigInteger that `unscaledValue()` makes for most decimals.
    */
  def unscaledLongByScaling(value: JBigDecimal): Long = value.movePointRight(value.scale).longValue

  /** The same bytes as `BigInteger.valueOf(unscaled).toByteArray`: big endian two's complement, shortest form. */
  def toByteArray(unscaled: Long): Array[Byte] = {
    val bytes = new Array[Byte](byteLength(unscaled))
    writeBigEndian(unscaled, bytes, 0, bytes.length)
    bytes
  }

  /** The number of bytes `BigInteger.toByteArray` uses for this value: bitLength / 8 + 1. */
  def byteLength(unscaled: Long): Int = {
    // For negative values BigInteger.bitLength counts the bits of the complement.
    val magnitudeBits = 64 - java.lang.Long.numberOfLeadingZeros(unscaled ^ (unscaled >> 63))
    magnitudeBits / 8 + 1
  }

  /** Writes the lowest `length` bytes of `value` into `out` at `offset`, most significant first. */
  def writeBigEndian(value: Long, out: Array[Byte], offset: Int, length: Int): Unit = {
    var remaining = value
    var i = offset + length - 1
    while (i >= offset) {
      out(i) = remaining.toByte
      remaining = remaining >> 8
      i -= 1
    }
  }

  /**
    * Reads `length` big endian two's complement bytes as a Long, like `new BigInteger(bytes).longValue`.
    * The caller makes sure that 1 <= length <= 8.
    */
  def readLong(bytes: Array[Byte], offset: Int, length: Int): Long = {
    // The first byte carries the sign, so it is sign extended. The others are unsigned.
    var result = bytes(offset).toLong
    var i = offset + 1
    while (i < offset + length) {
      result = (result << 8) | (bytes(i) & 0xff)
      i += 1
    }
    result
  }

  /** True when two's complement bytes of this length fit in a Long. Empty input is left to Avro, which rejects it. */
  def fitsInLong(length: Int): Boolean = length >= 1 && length <= 8

  /**
    * The same value as `new java.math.BigDecimal(new BigInteger(bytes), scale)`, wrapped in
    * a Scala BigDecimal with the default math context, as the implicit conversion of the
    * converter's result does.
    */
  def fromUnscaled(unscaled: Long, scale: Int): BigDecimal =
    BigDecimal(JBigDecimal.valueOf(unscaled, scale))

  /** Same as `readLong`, but reads with absolute gets, so the buffer's position does not move. */
  def readLong(buffer: ByteBuffer, offset: Int, length: Int): Long = {
    var result = buffer.get(offset).toLong
    var i = offset + 1
    while (i < offset + length) {
      result = (result << 8) | (buffer.get(i) & 0xff)
      i += 1
    }
    result
  }
}
