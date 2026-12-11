package com.sksamuel.avro4s

import java.io.{IOException, InputStream}
import java.lang.reflect.Field
import org.apache.avro.AvroRuntimeException
import org.apache.avro.file.DataFileStream
import org.apache.avro.io.{BinaryDecoder, DatumReader}
import scala.util.control.NonFatal

/** Checks Avro's buffered block boundary without replacing its parser or decompressor. */
private[avro4s] final class CheckedDataFileStream[T](in: InputStream, reader: DatumReader[T],
                                                   inspectFraming: Boolean = true)
  extends DataFileStream[T](in, reader) {
  private val access = if (inspectFraming) CheckedDataFileStream.access else None
  private[avro4s] def checksFraming: Boolean = access.isDefined

  override def hasNext: Boolean = access match {
    // Restricted runtimes or other Avro versions retain the previous public-API check.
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
            if (datum == null) throw new IOException("The file is likely corrupted or truncated inside a block header")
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

private object CheckedDataFileStream {
  // Package fields in Avro 1.12.2. A different layout or denied reflective access
  // must not prevent ordinary files from being read (including on the module path).
  val access: Option[FrameAccess] = try {
    val cls = classOf[DataFileStream[?]]
    if (cls.getPackage.getImplementationVersion != "1.12.2") None
    else {
      def field(name: String, expected: Class[?]): Field = {
        val result = cls.getDeclaredField(name)
        require(result.getType == expected)
        result.setAccessible(true)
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
