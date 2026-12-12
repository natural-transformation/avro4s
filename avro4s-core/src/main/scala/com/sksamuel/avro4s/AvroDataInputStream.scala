package com.sksamuel.avro4s

import java.io.InputStream

import com.sksamuel.avro4s.decoders.FieldSchemas

import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.file.DataFileStream
import org.apache.avro.io.DatumReader

import scala.util.{Failure, Success, Try}
import scala.util.control.NonFatal

/**
  * An implementation of [[AvroInputStream]] that reads values of type T
  * written as Avro.
  *
  * Avro data files contain the writer schema as part of the message payload. Therefore, no schema
  * is necessarily required to read the data back, and the decoder will then use the writer schema
  * present in the payload. Fields of T that the writer schema lacks take their Scala default, or None
  * for an Option.
  *
  * If a reader schema is provided, values are resolved from the writer schema to the reader schema
  * using Avro's schema resolution rules (defaults, aliases, type promotions), and a single decoder
  * is pre-built and used on each contained object.
  *
  * A [[Decoder]] must be provided (usually implicitly) that will marshall
  * avro records into instances of type T.
  *
  * @param in           the input stream to read from
  * @param writerSchema ignored: Avro always reads data files with the writer schema in the payload.
  *                     Kept for source compatibility.
  * @param readerSchema the schema to resolve the data to, usually AvroSchema[T]. Optional.
  * @param decoder      a mapping from the base avro type to an instance of T
  */
class AvroDataInputStream[T](in: InputStream,
                             writerSchema: Option[Schema],
                             readerSchema: Option[Schema])
                            (using decoder: Decoder[T]) extends AvroInputStream[T] {

  def this(in: InputStream, maybeWriterSchemaReaderSchema: Option[(Schema, Schema)])(using decoder: Decoder[T]) =
    this(in, maybeWriterSchemaReaderSchema.map(_._1), maybeWriterSchemaReaderSchema.map(_._2))

  // A null writer schema is replaced by the schema in the file; a null reader schema means "same as writer".
  private val datumReader: DatumReader[Any] =
    ReleasingData.createDatumReader(null, readerSchema.orNull).asInstanceOf[DatumReader[Any]]

  // Reads T straight from each block when the file's schema equals the reader schema.
  // It wraps the generic reader and uses it for everything else. See DirectDataFileReader.
  private val directReader = new DirectDataFileReader[T](datumReader, readerSchema, decoder)
  private val dataFileReader = new DataFileStream[Any](in, directReader)

  // With a reader schema, prepare once, right after the header is read.
  // The direct reader replaces the decode function when it applies, so the decoder
  // is still prepared exactly once, and a preparation failure fails this constructor.
  private val decodeT: Option[Any => T] =
    readerSchema.flatMap { schema =>
      if (directReader.prepareGiven()) None
      else {
        FieldSchemas.requireCompatibleUnits(dataFileReader.getSchema, schema)
        Some(decoder.decode(schema))
      }
    }

  // Without a reader schema, decode with the file's writer schema, prepared once for the stream.
  // A lazy val keeps no failed result: a failed preparation fails again on the next record.
  // With the direct path in place, this is used only when it does not apply
  // (Avro's fast reader switched off).
  private lazy val decodeWithWriterSchema: Any => T = decoder.decode(dataFileReader.getSchema)

  // A match instead of getOrElse: getOrElse would allocate a closure per record.
  // A direct reader already returned T, or a conversion failure to throw here.
  // Without a reader schema, a failed direct preparation is also reported here, for
  // the record it consumed (see DirectDataFileReader).
  private def decode(record: Any): T =
    if (directReader.isDirect || record.isInstanceOf[DirectDataFailure]) directReader.value(record)
    else decodeT match {
      case Some(decodeWithReaderSchema) => decodeWithReaderSchema(record)
      case None => decodeWithWriterSchema(record)
    }

  // When the input ends, Avro says that there are no more records, even inside a block. But then the
  // records of that block are still to come, so it says yes when it is asked again.
  private def hasRecord: Boolean = dataFileReader.hasNext || {
    if (dataFileReader.hasNext) throw new AvroRuntimeException("The file is likely corrupted or truncated")
    false
  }

  // All iterators of this stream share this one. It ends when the position in the file is lost: after
  // a block that cannot be read, or a record that cannot be read when its block cannot be skipped.
  // It is written by hand, because Iterator.unfold allocates a state, an Option and Trys per record.
  // Like that one, hasNext reads and decodes the next value, and next only gives it.
  private final class Values extends Iterator[Try[T]] {
    private var ended = false
    // True when hasNext has found something that next has not given yet: a value, or the failure of one.
    private var ready = false
    private var value: T = null.asInstanceOf[T]
    private var failure: Throwable = null

    override def hasNext: Boolean = {
      if (!ready && !ended) find()
      ready
    }

    override def next(): Try[T] = {
      if (!hasNext) Iterator.empty.next()
      val result = if (failure == null) Success(value) else Failure(failure)
      clear()
      result
    }

    /** The next value without a Try around it. */
    def nextValue(): T = {
      if (!hasNext) Iterator.empty.next()
      val result = value
      val error = failure
      clear()
      if (error != null) throw error
      result
    }

    private def clear(): Unit = {
      ready = false
      value = null.asInstanceOf[T]
      failure = null
    }

    private def find(): Unit = {
      val found =
        try hasRecord
        catch { case NonFatal(error) =>
          fail(error)
          ended = true
          false
        }
      if (found) read() else ended = true
    }

    private def read(): Unit =
      try {
        value = decode(nextRecord())
        ready = true
      } catch { case NonFatal(error) => fail(error) }

    private def fail(error: Throwable): Unit = {
      failure = error
      ready = true
    }

    private def nextRecord(): Any =
      try dataFileReader.next
      catch { case NonFatal(error) =>
        // in case of exception, skip to next block. Avro can do that only at the first record of a block.
        ended = Try(dataFileReader.nextBlock()).isFailure
        throw error
      }
  }

  private val values = new Values

  override def iterator: Iterator[T] = new Iterator[T] {
    override def hasNext: Boolean = values.hasNext
    override def next(): T = values.nextValue()
  }

  override def tryIterator: Iterator[Try[T]] = values

  override def close(): Unit = in.close()
}
