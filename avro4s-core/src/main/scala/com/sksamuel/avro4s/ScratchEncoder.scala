package com.sksamuel.avro4s

import org.apache.avro.SystemLimitException
import org.apache.avro.generic.{GenericDatumWriter, GenericFixed}
import org.apache.avro.io.{BinaryData, Encoder => AvroEncoder}
import org.apache.avro.util.Utf8

import java.nio.{ByteBuffer, ByteOrder}
import java.nio.charset.StandardCharsets
import java.util.Objects
import scala.annotation.nowarn
import scala.util.control.NonFatal

/**
  * An Avro binary encoder that writes into a growable byte array owned by one stream.
  *
  * Direct writers interleave encoding and writing. A stream therefore writes each
  * record here first and copies the bytes to the real encoder only when the whole
  * record succeeded. An encoder error (an oversized fixed string, a decimal that does
  * not fit, a throwing custom encoder) then leaves the real stream untouched, as on
  * the generic path. The array is reused for every record of the stream, so this costs no
  * allocation per record.
  *
  * Every method writes the bytes Avro's `BinaryEncoder` writes: the numbers through
  * Avro's own `BinaryData`, the same helpers `BufferedBinaryEncoder` uses, and the
  * framing (lengths, item counts, block ends) by the same rules. It extends the plain
  * `Encoder` rather than `BinaryEncoder` because that class allocates a 63-byte string
  * buffer per instance, and a stream per message would pay it every time. Short ASCII
  * strings are written straight into the array instead. Not thread-safe: a stream is
  * used by one thread at a time, and each stream owns its own scratch encoder.
  */
private[avro4s] final class ScratchEncoder(initialSize: Int, deferWriterErrors: Boolean = false) extends AvroEncoder {

  import ScratchEncoder.{EncoderBufferSize, EncoderBypassLimit, MaxShortString, grownCapacity, isAscii}

  private var buf = new Array[Byte](initialSize)
  private var pos = 0

  // One long value (a string or a byte array) of the current record: the first
  // longValueLength bytes of longValue, or null. They are not copied into buf, which saves
  // one copy. The record is the bytes of buf up to longValueAt, then these bytes, then the
  // rest of buf. The array can belong to the user. Like the generic path, the stream reads
  // it once more after the whole record was encoded, and never after the write. Only the
  // first long value of a record is kept here. A record of several costs one more copy of
  // the others, and buf grows to hold them.
  private var longValue: Array[Byte] = null
  private var longValueLength = 0
  private var longValueAt = 0

  /** True when the error leaving the stream came from Avro's generic writer. */
  private[avro4s] var inGenericWrite: Boolean = false

  // The generic path encodes every field before Avro writes any of them. A
  // writer error must therefore wait for the remaining encoders to succeed.
  private var pending: ScratchEncoder.WriterFailure = null

  // True while that writer writes one value that nothing changes before the record is complete.
  private var inSingleValue: Boolean = false

  /** The small-map collector this stream lends to map writers. Created on first use. */
  private[avro4s] var mapEntries: encoders.MapEntries = null

  def reset(): Unit = {
    pos = 0
    longValue = null
    pending = null
    inGenericWrite = false
    inSingleValue = false
  }

  def writeGeneric(writer: GenericDatumWriter[Any], datum: AnyRef): Unit =
    if (pending == null) {
      inGenericWrite = true
      // Only a standalone value's array is stable until the end of the record.
      // A user collection may reuse the same array for successive elements.
      inSingleValue = datum.isInstanceOf[Utf8] || datum.isInstanceOf[ByteBuffer] || datum.isInstanceOf[GenericFixed]
      try writer.write(datum, this)
      catch {
        // A custom datum may also fail to link its implementation. Keep VM
        // failures, interruption and control flow immediate.
        case error: Throwable if deferWriterErrors && (NonFatal(error) || error.isInstanceOf[LinkageError]) =>
          pending = new ScratchEncoder.WriterFailure(error, pos, longValue)
      }
      inGenericWrite = false
      inSingleValue = false
    }

  // A later encoding error bypasses this step and discards the entire record.
  // Otherwise reproduce just the prefix preceding the first writer failure.
  def finishRecord(): Unit =
    if (pending != null) {
      pos = pending.end
      longValue = pending.longValue
      inGenericWrite = true
      throw pending.error
    }

  /** The number of bytes written since the last reset. */
  def size: Int = if (longValue == null) pos else Math.addExact(pos, longValueLength)

  /** A copy of the bytes written since the last reset. */
  def toByteArray: Array[Byte] = {
    val bytes = java.util.Arrays.copyOf(buf, size)
    if (longValue != null) {
      System.arraycopy(longValue, 0, bytes, longValueAt, longValueLength)
      System.arraycopy(buf, longValueAt, bytes, longValueAt + longValueLength, pos - longValueAt)
    }
    bytes
  }

  /**
    * Copies the bytes written since the last reset, unchanged, to `out`.
    *
    * A buffered encoder collects small writes in its own buffer and sends a large one
    * straight to the stream below it. On an unbuffered file or socket each of those is a
    * system call. So bytes that are too many for one small write, but still fit into the
    * buffer, are copied in small pieces. Then the encoder keeps collecting records.
    *
    * The size of the buffer is Avro's default, the one all our own streams use. Avro does
    * not tell the size of another buffer. So an encoder that a user made with a larger one
    * collects only records of up to the default size.
    */
  def copyTo(out: AvroEncoder): Unit =
    if (longValue == null) copy(buf, 0, pos, out)
    else {
      copy(buf, 0, longValueAt, out)
      copy(longValue, 0, longValueLength, out)
      copy(buf, longValueAt, pos, out)
    }

  private def copy(bytes: Array[Byte], from: Int, until: Int, out: AvroEncoder): Unit = {
    val maxPiece = if (until - from <= EncoderBufferSize) EncoderBypassLimit else Int.MaxValue
    var start = from
    while (start < until) {
      val length = Math.min(maxPiece, until - start)
      out.writeFixed(bytes, start, length)
      start += length
    }
  }

  // The array doubles when a record needs more room, and it is never shrunk. So a
  // stream keeps an array as large as its largest record for as long as it lives.
  // That is the price of no allocation per record. A stream that writes one huge
  // record among small ones holds that memory until the stream is dropped.
  private def ensure(n: Int): Unit =
    // Written as a subtraction, because `pos + n` can overflow.
    if (n > buf.length - pos) buf = java.util.Arrays.copyOf(buf, grownCapacity(buf.length, pos.toLong + n))

  /**
    * Makes room for `n` bytes and returns the offset where they go in [[array]].
    * The caller fills exactly those bytes right away. Direct writers use this to format
    * a value (a decimal, ...) in place, without a temporary array.
    */
  def reserve(n: Int): Int = {
    ensure(n)
    val offset = pos
    pos += n
    offset
  }

  // Floats and doubles have no framing between items. Grow once for the
  // whole block, including its terminating zero. Check the full size before
  // narrowing to Int, just as for a record written one element at a time.
  def reserveArrayBlock(count: Int, width: Int): ByteBuffer = {
    setItemCount(count)
    val length = count.toLong * width
    val needed = pos + length + 1
    if (needed > buf.length) {
      // Leave space for trailing fields so a single scalar needn't copy the entire array.
      // Never round down an oversized request. grownCapacity must still reject it.
      val roomy = if (needed <= ScratchEncoder.MaxCapacity - ScratchEncoder.ArrayHeadroom)
        needed + ScratchEncoder.ArrayHeadroom else needed
      buf = java.util.Arrays.copyOf(buf, grownCapacity(buf.length, roomy))
    }
    val block = ByteBuffer.wrap(buf, pos, length.toInt).order(ByteOrder.LITTLE_ENDIAN)
    pos += length.toInt
    writeArrayEnd()
    block
  }

  /**
    * The current array, for the bytes that [[reserve]] made room for. Valid until the next
    * write, which may replace it. It is not the whole record: see [[toByteArray]].
    */
  def array: Array[Byte] = buf

  // ---- primitives, through Avro's BinaryData ----

  override def writeNull(): Unit = ()

  override def writeBoolean(b: Boolean): Unit = {
    ensure(1)
    pos += BinaryData.encodeBoolean(b, buf, pos)
  }

  override def writeInt(n: Int): Unit = {
    ensure(5)
    pos += BinaryData.encodeInt(n, buf, pos)
  }

  override def writeLong(n: Long): Unit = {
    ensure(10)
    pos += BinaryData.encodeLong(n, buf, pos)
  }

  override def writeFloat(f: Float): Unit = {
    ensure(4)
    pos += BinaryData.encodeFloat(f, buf, pos)
  }

  override def writeDouble(d: Double): Unit = {
    ensure(8)
    pos += BinaryData.encodeDouble(d, buf, pos)
  }

  override def writeFixed(bytes: Array[Byte], start: Int, len: Int): Unit =
    if (inSingleValue) writeStable(bytes, start, len) else copyIn(bytes, start, len)

  private def copyIn(bytes: Array[Byte], start: Int, len: Int): Unit = {
    ensure(len)
    System.arraycopy(bytes, start, buf, pos, len)
    pos += len
  }

  // Writes bytes that do not change before the record is complete. Avro's encoder does not
  // collect so many bytes in its own buffer either, see copyTo. A value in the middle of an
  // array is rare. It is copied, because a field for its start would make every encoder larger.
  private def writeStable(bytes: Array[Byte], start: Int, len: Int): Unit =
    if (len <= EncoderBypassLimit || start != 0 || longValue != null) copyIn(bytes, start, len)
    else {
      // A fixed value that is too short must fail here, where a copy would, and not in copyTo.
      Objects.checkFromIndexSize(start, len, bytes.length)
      longValueLength = len
      longValue = bytes
      longValueAt = pos
    }

  private def writeZero(): Unit = {
    ensure(1)
    buf(pos) = 0
    pos += 1
  }

  // ---- strings and bytes: a length, then the bytes, as BinaryEncoder writes them ----

  override def writeString(utf8: Utf8): Unit = writeBytes(utf8.getBytes, 0, utf8.getByteLength)

  /**
    * The bytes of `BinaryEncoder.writeString(String)`: the length and the UTF-8 bytes of
    * `getBytes(UTF_8)`, which also turns unpaired surrogates into '?'. A short ASCII
    * string is copied straight into the array, so it allocates nothing. Avro allocates
    * nothing for strings of up to 63 ASCII chars, so the limit is the same here. The lower
    * limit of [[writeUtf8]] is for strings that cost Avro's path an array too.
    */
  override def writeString(string: String): Unit =
    if (ScratchEncoder.isShortAscii(string)) writeShortAscii(string)
    else writeEncoded(string.getBytes(StandardCharsets.UTF_8))

  /**
    * The bytes of `writeString(new Utf8(string))`, without the Utf8. The Utf8 constructor
    * rejects a string with more bytes than Avro's configured maximum. The same check runs
    * here, on the exact number of bytes, so the same strings fail with the same exception.
    */
  def writeUtf8(string: String): Unit =
    if (isShortAscii(string)) {
      SystemLimitException.checkMaxStringLength(string.length)
      writeShortAscii(string)
    } else {
      val bytes = string.getBytes(StandardCharsets.UTF_8)
      SystemLimitException.checkMaxStringLength(bytes.length)
      writeEncoded(bytes)
    }

  // Writes the bytes of a string. Nothing else refers to the array.
  private def writeEncoded(bytes: Array[Byte]): Unit = writeStableBytes(bytes, 0, bytes.length)

  /**
    * The bytes of `writeBytes`, of an array that does not change before the record is
    * complete. A long array is not copied here. The stream reads it at the end of the record.
    */
  def writeStableBytes(bytes: Array[Byte], start: Int, len: Int): Unit = {
    writeInt(len)
    writeStable(bytes, start, len)
  }

  // The UTF-8 bytes of an ASCII string are its chars. A longer string does not take this
  // way: charAt costs time per char, and getBytes(UTF_8) checks and copies it faster, for
  // one byte array.
  private def isShortAscii(string: String): Boolean =
    string.length <= MaxShortString && isAscii(string)

  // This getBytes copies the low byte of every char into our array in one block. It is
  // deprecated because that is wrong for other chars, but not marked for removal. Every
  // char is ASCII here, so the copy is exact. Copying the chars in a loop is slower.
  @nowarn("cat=deprecation")
  private def writeShortAscii(string: String): Unit = {
    val length = string.length
    writeInt(length)
    ensure(length)
    string.getBytes(0, length, buf, pos)
    pos += length
  }

  override def writeBytes(bytes: ByteBuffer): Unit = {
    val length = bytes.limit() - bytes.position()
    if (length == 0) writeZero()
    else {
      writeInt(length)
      writeFixed(bytes)
    }
  }

  override def writeBytes(bytes: Array[Byte], start: Int, len: Int): Unit =
    if (len == 0) writeZero()
    else {
      writeInt(len)
      writeFixed(bytes, start, len)
    }

  // ---- enums, unions, arrays and maps: one block with a count, then a zero ----

  override def writeEnum(e: Int): Unit = writeInt(e)

  override def writeIndex(unionIndex: Int): Unit = writeInt(unionIndex)

  override def writeArrayStart(): Unit = ()

  override def setItemCount(itemCount: Long): Unit = if (itemCount > 0) writeLong(itemCount)

  override def startItem(): Unit = ()

  override def writeArrayEnd(): Unit = writeZero()

  override def writeMapStart(): Unit = ()

  override def writeMapEnd(): Unit = writeZero()

  override def flush(): Unit = ()
}

private[avro4s] object ScratchEncoder {

  /**
    * Size of a stream's scratch array. It doubles when a record needs more.
    *
    * Many applications write one small message per stream or Kafka call, and pay for the
    * whole array each time. A larger record pays for the smaller arrays it outgrows. The
    * choice is for the small message. Measured bytes per message, with 128 and with 512:
    * a record of three short fields takes 2720 and 3104 on a stream, 264 and 648 in the
    * Kafka serde. An order of 14 fields takes 7336 and 6920, and 1552 and 1136.
    *
    * A larger message of text can take more memory than on the generic path, because the
    * array grows several times: ten strings of 100 chars take about 6700 bytes on a stream
    * of their own, and 5300 on the generic path. In return it is written faster.
    */
  val InitialSize: Int = 128

  // Extra bytes on array growth for small fields that follow the payload.
  private inline val ArrayHeadroom = 64

  // The largest array the JVM allocates. A record must fit into it.
  private inline val MaxCapacity = 2147483639 // Int.MaxValue - 8

  // Two numbers of Avro's BufferedBinaryEncoder: the size of its buffer, and the largest
  // write it collects there. It sends a larger write straight to the stream below it.
  private inline val EncoderBufferSize = 2048
  private inline val EncoderBypassLimit = 512

  // writeUtf8 checks strings of up to this many chars for ASCII, and allocates nothing for
  // them. Scanning longer ones first makes strings with other chars slower than getBytes alone.
  private inline val MaxShortString = 24

  // Avro's binary encoder writes ASCII strings of up to this many chars from its own buffer.
  private inline val MaxAvroShortString = 63

  /**
    * The size of the array that replaces a full one of `capacity` bytes, so that `needed`
    * bytes fit. It doubles, up to the largest array the JVM allows.
    */
  def grownCapacity(capacity: Int, needed: Long): Int =
    if (needed > MaxCapacity)
      throw new Avro4sEncodingException(s"Cannot write a record of $needed bytes: the limit is $MaxCapacity bytes per record")
    else Math.min(Math.max(capacity * 2L, needed), MaxCapacity).toInt

  /** True for a string that Avro's own binary encoder, too, writes without an allocation. */
  def isShortAscii(string: String): Boolean =
    string.length <= MaxAvroShortString && isAscii(string)

  // All ASCII chars are below 0x80. It stops at the first other char, as Avro's own check
  // does. So text in another script, such as Chinese or Russian, is not scanned in vain.
  private def isAscii(string: String): Boolean = {
    val length = string.length
    var i = 0
    while (i < length && string.charAt(i) < 0x80) i += 1
    i == length
  }

  private final class WriterFailure(val error: Throwable, val end: Int, val longValue: Array[Byte])

  /**
    * Writes `length` raw bytes that `fill` formats into an array at an offset.
    *
    * On a stream's scratch encoder the bytes are formatted in place, in the stream's own
    * array, so nothing is allocated. Any other encoder (a caller that uses a direct
    * writer on its own encoder) gets a fresh array of exactly `length` bytes. There is no
    * shared buffer, so this is safe from any thread.
    */
  inline def writeFormatted(out: AvroEncoder, length: Int)(inline fill: (Array[Byte], Int) => Unit): Unit =
    out match {
      case scratch: ScratchEncoder =>
        val offset = scratch.reserve(length)
        fill(scratch.array, offset)
      case _ =>
        val bytes = new Array[Byte](length)
        fill(bytes, 0)
        out.writeFixed(bytes, 0, length)
    }
}
