package com.sksamuel.avro4s.avroutils

import java.util.UUID

/**
  * Converts a [[UUID]] to and from its 36 character text form, as ASCII bytes.
  *
  * `UUID.toString` builds a String, and `new Utf8(string)` then copies it into a
  * second byte array. Writing the hex digits straight into one byte array keeps
  * only the bytes the [[org.apache.avro.util.Utf8]] result needs.
  *
  * Parsing reads the bytes of a `Utf8` directly, so decoding does not need a
  * String either. It only accepts the canonical form. Every other input returns
  * null, and the caller hands it to `UUID.fromString`, which keeps its exact
  * leniency and its exceptions.
  */
private[avro4s] object UuidText {

  /** The length of the canonical form, for example 123e4567-e89b-12d3-a456-426614174000. */
  val Length = 36

  // UUID.toString writes lower case hex digits.
  private val HexDigits: Array[Byte] = "0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.US_ASCII)

  /** Returns the same characters as `uuid.toString`, as ASCII bytes. */
  def toAsciiBytes(uuid: UUID): Array[Byte] = {
    val out = new Array[Byte](Length)
    writeAscii(uuid, out, 0)
    out
  }

  /** Fill exactly 36 bytes in the region reserved by a binary stream. */
  def writeAscii(uuid: UUID, out: Array[Byte], offset: Int): Unit = {
    val msb = uuid.getMostSignificantBits
    val lsb = uuid.getLeastSignificantBits
    writeGroup(msb >>> 48, out, offset)
    writeGroup(msb >>> 32, out, offset + 4)
    out(offset + 8) = '-'
    writeGroup(msb >>> 16, out, offset + 9)
    out(offset + 13) = '-'
    writeGroup(msb, out, offset + 14)
    out(offset + 18) = '-'
    writeGroup(lsb >>> 48, out, offset + 19)
    out(offset + 23) = '-'
    writeGroup(lsb >>> 32, out, offset + 24)
    writeGroup(lsb >>> 16, out, offset + 28)
    writeGroup(lsb, out, offset + 32)
  }

  /** One 16-bit group, most significant digit first. */
  private inline def writeGroup(value: Long, out: Array[Byte], offset: Int): Unit = {
    val bits = value.toInt
    out(offset) = HexDigits((bits >>> 12) & 15)
    out(offset + 1) = HexDigits((bits >>> 8) & 15)
    out(offset + 2) = HexDigits((bits >>> 4) & 15)
    out(offset + 3) = HexDigits(bits & 15)
  }

  /**
    * Parses the first `length` bytes when they hold the canonical form:
    * 36 ASCII characters, hex digits in either case and dashes at 8, 13, 18 and 23.
    * `UUID.fromString` accepts exactly these strings and returns the same value for them.
    * Returns null for any other input, so the caller can fall back to `UUID.fromString`.
    */
  def parseOrNull(bytes: Array[Byte], length: Int): UUID = {
    if (length != Length || bytes(8) != '-' || bytes(13) != '-' || bytes(18) != '-' || bytes(23) != '-') null
    else {
      // Each part is at most 48 bits, so a negative result can only mean a bad digit.
      val msb1 = parseHex(bytes, 0, 8)
      val msb2 = parseHex(bytes, 9, 4)
      val msb3 = parseHex(bytes, 14, 4)
      val lsb1 = parseHex(bytes, 19, 4)
      val lsb2 = parseHex(bytes, 24, 12)
      if ((msb1 | msb2 | msb3 | lsb1 | lsb2) < 0) null
      else new UUID(msb1 << 32 | msb2 << 16 | msb3, lsb1 << 48 | lsb2)
    }
  }

  /** Parses `digits` hex digits starting at `offset`. Returns -1 when one is not a hex digit. */
  private def parseHex(bytes: Array[Byte], offset: Int, digits: Int): Long = {
    var result = 0L
    var i = offset
    while (i < offset + digits) {
      val nibble = hexValue(bytes(i))
      if (nibble < 0) return -1L
      result = (result << 4) | nibble
      i += 1
    }
    result
  }

  private def hexValue(b: Byte): Int =
    if (b >= '0' && b <= '9') b - '0'
    else if (b >= 'a' && b <= 'f') b - 'a' + 10
    else if (b >= 'A' && b <= 'F') b - 'A' + 10
    else -1
}
