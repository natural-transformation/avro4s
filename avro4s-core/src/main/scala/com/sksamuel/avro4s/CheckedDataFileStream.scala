package com.sksamuel.avro4s

import java.io.{IOException, InputStream}
import java.lang.reflect.{Field, Modifier}
import java.nio.ByteBuffer
import org.apache.avro.AvroRuntimeException
import org.apache.avro.file.DataFileStream
import org.apache.avro.io.{BinaryDecoder, DatumReader, DecoderFactory}
import scala.util.control.NonFatal

/** Checks Avro's buffered block boundary without replacing its parser or decompressor. */
private[avro4s] final class CheckedDataFileStream[T](in: InputStream, reader: DatumReader[T],
                                                   access: Option[CheckedDataFileStream.FrameAccess])
  extends DataFileStream[T](in, reader) {
  def this(in: InputStream, reader: DatumReader[T], inspectFraming: Boolean = true) =
    this(in, reader, if (inspectFraming) CheckedDataFileStream.access else None)

  private[avro4s] def checksFraming: Boolean = access.isDefined

  private var previousBuffer: ByteBuffer = null
  private var blockDecoder: BinaryDecoder = null

  private def truncatedHeader(cause: Throwable = null): AvroRuntimeException =
    new AvroRuntimeException(new IOException("The file is likely corrupted or truncated inside a block header", cause))

  /** Called only at a block boundary, after hasNext has reported a block. */
  def nextBlockDecoder(): BinaryDecoder = {
    // EOF inside the size leaves the new count but the previous block in Avro.
    // Different counts make nextBlock reject the position. Equal counts can
    // return the old buffer. A real block has a fresh view, even for equal data
    // or a reused backing array, so compare the objects by identity.
    val bytes = try nextBlock() catch {
      case e: IllegalStateException => throw truncatedHeader(e)
    }
    if (bytes == null || (bytes eq previousBuffer)) throw truncatedHeader()
    previousBuffer = bytes
    blockDecoder = DecoderFactory.get().binaryDecoder(
      bytes.array(), bytes.arrayOffset() + bytes.position(), bytes.remaining(), blockDecoder)
    blockDecoder
  }

  override def hasNext: Boolean = access match {
    // Without field access, ask again after EOF. Avro can return false for a
    // truncated block, then true because records in that block are still due.
    case None => super.hasNext || {
      if (super.hasNext) throw new AvroRuntimeException("The file is likely corrupted or truncated")
      false
    }
    case Some(fields) =>
      try {
        while (true) {
          val startedBlock = fields.remaining(this) == 0 && !fields.input(this).isEnd
          val found = super.hasNext
          val remaining = fields.remaining(this)
          val datum = fields.datum(this)
          if (found) {
            if (remaining < 0) throw new IOException(s"Block count is negative: $remaining")
            if (datum == null) throw truncatedHeader()
            return true
          }
          if (!startedBlock && remaining == 0) return false
          // A complete, empty block is harmless. Continue with the next block.
          if (remaining != 0 || datum == null || !datum.isEnd)
            throw new IOException("The file is likely corrupted or truncated inside a block")
          fields.clearDatum(this)
        }
        false
      } catch { case error: IOException => throw new AvroRuntimeException(error) }
  }
}

private[avro4s] object CheckedDataFileStream {
  private val avro = classOf[DataFileStream[?]].getPackage
  val access: Option[FrameAccess] = accessFor(avro.getImplementationTitle, avro.getImplementationVersion)

  // Package fields in Avro 1.12.2. A different layout or denied reflective access
  // must not prevent ordinary files from being read (including on the module path).
  // An assembly can replace both manifest attributes with the application's.
  // Only an Avro manifest can identify a different Avro version.
  def accessFor(title: => String, version: => String): Option[FrameAccess] = try {
    val cls = classOf[DataFileStream[?]]
    val reported = if (title == "Apache Avro") version else null
    if (reported != null && !reported.isBlank && reported != "1.12.2") None
    else {
      def field(name: String, expected: Class[?]): Field = {
        val result = cls.getDeclaredField(name)
        require(result.getType == expected && !Modifier.isStatic(result.getModifiers) &&
          !Modifier.isFinal(result.getModifiers) && result.trySetAccessible())
        result
      }
      Some(new FrameAccess(field("vin", classOf[BinaryDecoder]),
        field("blockRemaining", java.lang.Long.TYPE), field("datumIn", classOf[BinaryDecoder])))
    }
  } catch { case NonFatal(_) | _: LinkageError => None }

  final class FrameAccess(inputField: Field, remainingField: Field, datumField: Field) {
    def input(stream: DataFileStream[?]): BinaryDecoder = inputField.get(stream).asInstanceOf[BinaryDecoder]
    def remaining(stream: DataFileStream[?]): Long = remainingField.getLong(stream)
    def datum(stream: DataFileStream[?]): BinaryDecoder = datumField.get(stream).asInstanceOf[BinaryDecoder]
    def clearDatum(stream: DataFileStream[?]): Unit = datumField.set(stream, null)
  }
}
