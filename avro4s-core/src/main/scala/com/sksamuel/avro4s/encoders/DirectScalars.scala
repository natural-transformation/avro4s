package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.avroutils.{DecimalBytes, UuidText}
import com.sksamuel.avro4s.{Avro4sEncodingException, Encoder, GenericFallbackWriter, NamedDirectWriter, ScratchEncoder}
import org.apache.avro.{Schema, SystemLimitException}
import org.apache.avro.generic.GenericFixed
import org.apache.avro.io.{Encoder => AvroEncoder}
import org.apache.avro.util.Utf8

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/**
  * Writes a String that the generic path turns into a [[Utf8]].
  *
  * A stream's scratch encoder writes the same bytes without the Utf8, and applies the same
  * length limit. Short ASCII strings allocate nothing there, other strings one byte
  * array. A null String fails with a NullPointerException, as `new Utf8(null)` does.
  */
private[avro4s] object Utf8StringDirectWriter extends NamedDirectWriter[String]("string") {

  override def write(value: String, out: AvroEncoder): Unit = out match {
    case scratch: ScratchEncoder => scratch.writeUtf8(value)
    // Any other encoder: a caller uses the direct writer on its own encoder.
    case _ if ScratchEncoder.isShortAscii(value) =>
      SystemLimitException.checkMaxStringLength(value.length)
      out.writeString(value)
    case _ => out.writeString(new Utf8(value))
  }
}

/**
  * Writes a String for a schema with `avro.java.string = String`. The generic value is
  * the String itself. A null String fails inside Avro's generic writer, so it
  * keeps the generic path and its error.
  */
private[avro4s] final class JavaStringDirectWriter(encoder: Encoder[String], schema: Schema) extends NamedDirectWriter[String]("string") {
  // Built on first use only. StringEncoder's function for this schema is the identity,
  // so building it later prepares no user code. Built by a method, see GenericFallbackWriter.
  @transient private lazy val fallback = newFallback
  private def newFallback = new GenericFallbackWriter(encoder, schema)

  // The generic path writes a null as the union's null branch, or fails without one.
  override def writeInUnion(value: String, union: Schema, out: AvroEncoder): Boolean =
    value != null && super.writeInUnion(value, union, out)

  override def write(value: String, out: AvroEncoder): Unit =
    if (value == null) fallback.write(value, out)
    else out.writeString(value)
}

/** Writes a String as BYTES: its UTF-8 bytes with a length prefix. */
private[avro4s] object BytesStringDirectWriter extends NamedDirectWriter[String]("bytes") {
  override def write(value: String, out: AvroEncoder): Unit = {
    val bytes = value.getBytes(StandardCharsets.UTF_8)
    DirectBytes.writeArray(bytes, 0, bytes.length, out)
  }
}

/**
  * Writes a String as FIXED: its UTF-8 bytes padded with zeros, without building the
  * padded array. Too long strings fail with the generic path's exception and message.
  */
private[avro4s] final class FixedStringDirectWriter(schema: Schema) extends NamedDirectWriter[String](schema.getFullName) {
  private val size = schema.getFixedSize

  override def write(value: String, out: AvroEncoder): Unit = {
    val bytes = value.getBytes(StandardCharsets.UTF_8)
    if (bytes.length > size)
      throw new Avro4sEncodingException(s"Cannot write string with ${bytes.length} bytes to fixed type of size ${schema.getFixedSize}")
    out.writeFixed(bytes, 0, bytes.length)
    DirectBytes.writeZeros(size - bytes.length, out)
  }
}

private[encoders] object DirectBytes {
  // Shared and never written to, so it is safe to use from any thread.
  private val Zeros = new Array[Byte](64)

  def writeZeros(count: Int, out: AvroEncoder): Unit = {
    var left = count
    while (left > 0) {
      val n = Math.min(left, Zeros.length)
      out.writeFixed(Zeros, 0, n)
      left -= n
    }
  }

  /** Writes the remaining bytes of a buffer as BYTES, as `BinaryEncoder.writeBytes(ByteBuffer)` does. */
  def writeBuffer(buffer: ByteBuffer, out: AvroEncoder): Unit =
    // A heap buffer is written from its array. This skips the read-only view and the
    // copy that BufferedBinaryEncoder makes of every ByteBuffer.
    if (buffer.hasArray) writeArray(buffer.array, buffer.arrayOffset + buffer.position, buffer.remaining, out)
    else out.writeBytes(buffer)

  /**
    * Writes a part of an array as BYTES. A stream's scratch encoder copies a long one only
    * once, when the record is complete. The generic path reads the array then, too.
    */
  def writeArray(bytes: Array[Byte], start: Int, length: Int, out: AvroEncoder): Unit = out match {
    case scratch: ScratchEncoder => scratch.writeStableBytes(bytes, start, length)
    case _ => out.writeBytes(bytes, start, length)
  }
}

/**
  * Writes a ByteBuffer that the generic path passes through unchanged. A null buffer
  * fails inside Avro's generic writer, so it keeps the generic path.
  */
private[avro4s] final class ByteBufferDirectWriter(encoder: Encoder[ByteBuffer], schema: Schema) extends NamedDirectWriter[ByteBuffer]("bytes") {
  // Built on first use only. ByteBufferEncoder's function for BYTES is the identity,
  // so building it later prepares no user code. Built by a method, see GenericFallbackWriter.
  @transient private lazy val fallback = newFallback
  private def newFallback = new GenericFallbackWriter(encoder, schema)

  // The generic path writes a null as the union's null branch, or fails without one.
  override def writeInUnion(value: ByteBuffer, union: Schema, out: AvroEncoder): Boolean =
    value != null && super.writeInUnion(value, union, out)

  override def write(value: ByteBuffer, out: AvroEncoder): Unit =
    if (value == null) fallback.write(value, out)
    else DirectBytes.writeBuffer(value, out)
}

/** Writes a byte array as BYTES, the bytes the generic `ByteBuffer.wrap(array)` writes. */
private[avro4s] object ByteArrayDirectWriter extends NamedDirectWriter[Array[Byte]]("bytes") {
  override def write(value: Array[Byte], out: AvroEncoder): Unit = DirectBytes.writeArray(value, 0, value.length, out)
}

/**
  * Writes the GenericFixed that a prepared encode function returns, as
  * `GenericDatumWriter.writeFixed` does: exactly `schema.getFixedSize` bytes.
  */
private[avro4s] final class EncodedFixedDirectWriter[T](encode: T => AnyRef, schema: Schema) extends NamedDirectWriter[T](schema.getFullName) {
  private val size = schema.getFixedSize

  override def write(value: T, out: AvroEncoder): Unit =
    out.writeFixed(encode(value).asInstanceOf[GenericFixed].bytes, 0, size)
}

/**
  * Writes the java.lang.String that a prepared encode function returns (for example
  * an ISO-8601 date). The generic writer writes it with `writeString(String)`.
  */
private[avro4s] final class EncodedStringDirectWriter[T](encode: T => AnyRef) extends NamedDirectWriter[T]("string") {
  override def write(value: T, out: AvroEncoder): Unit =
    out.writeString(encode(value).asInstanceOf[String])
}

/**
  * Writes a UUID as the generic path does: the 36 ASCII characters of `uuid.toString`,
  * which `UuidText` formats, written as a length and the bytes, as `writeString(Utf8)`
  * writes them. The generic Utf8 around the bytes is skipped.
  */
private[avro4s] object UuidDirectWriter extends NamedDirectWriter[java.util.UUID]("string") {
  override def write(value: java.util.UUID, out: AvroEncoder): Unit = out match {
    case scratch: ScratchEncoder if value != null =>
      SystemLimitException.checkMaxStringLength(UuidText.Length)
      scratch.writeInt(UuidText.Length)
      val offset = scratch.reserve(UuidText.Length)
      UuidText.writeAscii(value, scratch.array, offset)
    case _ =>
      val bytes = UuidText.toAsciiBytes(value)
      SystemLimitException.checkMaxStringLength(bytes.length)
      out.writeBytes(bytes, 0, bytes.length)
  }
}

/**
  * Writes a BigDecimal with a BYTES decimal schema, byte for byte as
  * `BigDecimalBytesEncoder` does: the unscaled value in minimal big-endian two's
  * complement, with a length prefix.
  *
  * The value is rounded to the schema's scale with HALF_UP, as encode does. When its
  * precision is at most `fastPrecision` (the schema's precision, capped at 18 digits),
  * the unscaled value fits in a Long and its bytes are formatted in place, without the
  * BigInteger, byte array and ByteBuffer of the generic path. Every other value goes
  * through encode's own function, which raises the generic path's errors.
  */
private[avro4s] final class DecimalBytesDirectWriter(encode: BigDecimal => AnyRef, scale: Int, fastPrecision: Int)
  extends NamedDirectWriter[BigDecimal]("bytes") {

  override def write(value: BigDecimal, out: AvroEncoder): Unit = {
    val scaled = value.underlying().setScale(scale, java.math.RoundingMode.HALF_UP)
    if (scaled.precision() <= fastPrecision) {
      val unscaled = DecimalBytes.unscaledLongByScaling(scaled)
      val length = DecimalBytes.byteLength(unscaled)
      out.writeInt(length)
      ScratchEncoder.writeFormatted(out, length)((bytes, offset) => DecimalBytes.writeBigEndian(unscaled, bytes, offset, length))
    } else DirectBytes.writeBuffer(encode(value).asInstanceOf[ByteBuffer], out)
  }
}

/**
  * Writes a BigDecimal with a FIXED decimal schema, byte for byte as
  * `BigDecimalFixedEncoder` does: the unscaled value sign extended to the fixed size.
  * The same fast path as [[DecimalBytesDirectWriter]], without the GenericFixed and its
  * array. Every other value goes through encode's own function.
  */
private[avro4s] final class DecimalFixedDirectWriter(encode: BigDecimal => AnyRef, schema: Schema, scale: Int, fastPrecision: Int)
  extends NamedDirectWriter[BigDecimal](schema.getFullName) {

  private val size = schema.getFixedSize

  override def write(value: BigDecimal, out: AvroEncoder): Unit = {
    val scaled = value.underlying().setScale(scale, java.math.RoundingMode.HALF_UP)
    val fast = scaled.precision() <= fastPrecision
    val unscaled = if (fast) DecimalBytes.unscaledLongByScaling(scaled) else 0L
    // Like encode: a value whose bytes do not fit the fixed size goes to the converter,
    // which raises the generic path's error.
    if (fast && DecimalBytes.byteLength(unscaled) <= size)
      ScratchEncoder.writeFormatted(out, size)((bytes, offset) => DecimalBytes.writeBigEndian(unscaled, bytes, offset, size))
    else out.writeFixed(encode(value).asInstanceOf[GenericFixed].bytes, 0, size)
  }
}
