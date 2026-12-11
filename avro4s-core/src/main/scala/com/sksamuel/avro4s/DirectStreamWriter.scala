package com.sksamuel.avro4s

import org.apache.avro.Schema
import org.apache.avro.file.DataFileWriter
import org.apache.avro.file.DataFileWriter.AppendWriteException
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.io.{BufferedBinaryEncoder, DirectBinaryEncoder, Encoder => AvroEncoder}

/**
  * The direct path of one output stream: a prepared [[DirectWriter]] and the stream's
  * own [[ScratchEncoder]].
  *
  * Each record is written to the scratch encoder first. On success its bytes are copied
  * to the stream. On failure the stream is left as the generic path leaves it:
  *
  *  - On the generic path, an error from an encoder (for example an oversized fixed
  *    string) happens before any byte reaches the stream. So nothing is copied.
  *  - On the generic path, an error from Avro's generic writer happens after the earlier
  *    bytes of the record were written to the binary encoder. Here it comes from inside a
  *    [[GenericFallbackWriter]]. The binary stream copies those same bytes and rethrows.
  *    The data stream rethrows it wrapped in an `AppendWriteException`, as
  *    `DataFileWriter.append` does.
  *
  * Not thread-safe, like the streams that own it. Each stream prepares its own direct
  * writer, as it prepared its own encode function before. Only an owner that passes a
  * [[PreparedEncoder]] to its streams shares one between them, on purpose.
  */
private[avro4s] final class DirectStreamWriter[T](root: DirectWriter[T]) {

  // The stream's scratch encoder while no record is being written. Null before the first
  // record, and while a record is in progress.
  private var idle: ScratchEncoder | Null = null

  /** Writes one record to a binary encoder. */
  def writeBinary(value: T, target: AvroEncoder): Unit = root match {
    // The generic path for the whole record needs no scratch encoder: it encodes the value
    // before it writes the first byte, and an error leaves the target as that path does.
    case generic: GenericFallbackWriter[T] => generic.write(value, target)
    case _ => writeThroughScratch(value, target)
  }

  private def encode(value: T, scratch: ScratchEncoder): Unit = {
    root.write(value, scratch)
    scratch.finishRecord()
  }

  private def writeThroughScratch(value: T, target: AvroEncoder): Unit = withScratch { scratch =>
    try encode(value, scratch)
    catch {
      case e: Throwable =>
        if (scratch.inGenericWrite) scratch.copyTo(target)
        throw e
    }
    scratch.copyTo(target)
  }

  /**
    * Writes one record and appends it to a container file. The datum is the scratch
    * encoder. The file's [[ScratchDatumWriter]] copies its bytes into the container block.
    */
  def writeDataFile(value: T, file: DataFileWriter[Any]): Unit = withScratch { scratch =>
    try encode(value, scratch)
    catch {
      // DataFileWriter.append wraps the generic writer's IOExceptions and
      // RuntimeExceptions, and only those, in an AppendWriteException.
      case e: (java.io.IOException | RuntimeException) if scratch.inGenericWrite => throw new AppendWriteException(e)
    }
    file.append(scratch)
  }

  /**
    * Writes one record and returns its bytes, the ones a binary stream would write.
    * An owner with one record per message, like the Kafka serde, needs no stream then.
    */
  def toBytes(value: T): Array[Byte] = withScratch { scratch =>
    encode(value, scratch)
    scratch.toByteArray
  }

  /**
    * Runs `use` with an empty scratch encoder.
    *
    * The field is emptied meanwhile. A custom encoder may write another record to the
    * same stream while it encodes. That nested write then finds no scratch encoder and
    * creates its own, so it cannot overwrite the half-written outer record.
    *
    * Inlined, so the block becomes part of the caller and no function is allocated.
    */
  private inline def withScratch[A](inline use: ScratchEncoder => A): A = {
    val scratch = takeScratch()
    try use(scratch)
    finally {
      // Release the long value and any deferred exception, also after a failure.
      scratch.reset()
      idle = scratch
    }
  }

  private def takeScratch(): ScratchEncoder = {
    val scratch = idle
    if (scratch == null) new ScratchEncoder(ScratchEncoder.InitialSize, deferWriterErrors = true)
    else {
      idle = null
      scratch
    }
  }
}

private[avro4s] object DirectStreamWriter {

  /**
    * Prepares the direct path for a stream.
    *
    * Every direct writer checks the schema like `Encoder.encode` and prepares nested
    * encoders in the same order. A custom encoder without a direct writer of its own is
    * prepared through its `encode(schema)`, once. So a failure here is the failure the
    * generic path raises, at the same call. It is not caught, and nothing is prepared a
    * second time here.
    */
  def prepare[T](encoder: Encoder[T], schema: Schema): DirectStreamWriter[T] =
    new DirectStreamWriter(DirectWriter.forStream(encoder, schema))

  /**
    * True for Avro's two plain binary encoders, the only targets of the direct path.
    *
    * The direct path writes a record as plain binary bytes and copies them with
    * `writeFixed`. The blocking binary encoders write arrays and maps in blocks with
    * byte counts, so they must see every call of the generic writer. They are
    * subclasses of the plain encoders, so the exact class is checked. JSON and any other
    * encoder also keep the generic path.
    */
  def isPlainBinary(out: AvroEncoder): Boolean =
    out != null && ((out.getClass eq classOf[BufferedBinaryEncoder]) || (out.getClass eq classOf[DirectBinaryEncoder]))
}

/**
  * The datum writer of a data stream. The stream appends a [[ScratchEncoder]] that holds
  * one record the direct path already wrote. Its bytes are copied into the container
  * block unchanged.
  *
  * The stream's `writer` is public, so other code can append generic records to it.
  * Those are written by Avro's generic writer.
  */
private[avro4s] final class ScratchDatumWriter(schema: Schema) extends GenericDatumWriter[Any](schema) {

  override def write(datum: Any, out: AvroEncoder): Unit = datum match {
    case scratch: ScratchEncoder => scratch.copyTo(out)
    case _ => super.write(datum, out)
  }
}
