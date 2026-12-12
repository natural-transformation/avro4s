package com.sksamuel.avro4s

import java.io.{IOException, InputStream}

import com.sksamuel.avro4s.decoders.FieldSchemas

import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.io.{BinaryDecoder, DatumReader}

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
class AvroDataInputStream[T] private[avro4s] (in: InputStream,
                                             writerSchema: Option[Schema],
                                             readerSchema: Option[Schema],
                                             inspectFraming: Boolean)
                                            (using decoder: Decoder[T]) extends AvroInputStream[T] {

  def this(in: InputStream, writerSchema: Option[Schema], readerSchema: Option[Schema])(using decoder: Decoder[T]) =
    this(in, writerSchema, readerSchema, inspectFraming = true)

  def this(in: InputStream, maybeWriterSchemaReaderSchema: Option[(Schema, Schema)])(using decoder: Decoder[T]) =
    this(in, maybeWriterSchemaReaderSchema.map(_._1), maybeWriterSchemaReaderSchema.map(_._2))

  // A null writer schema is replaced by the schema in the file; a null reader schema means "same as writer".
  private val datumReader: DatumReader[Any] =
    ReleasingData.createDatumReader(null, readerSchema.orNull).asInstanceOf[DatumReader[Any]]

  // Reads T straight from each block when the file's schema equals the reader schema.
  // It wraps the generic reader and uses it for everything else. See DirectDataFileReader.
  private val directReader = new DirectDataFileReader[T](datumReader, readerSchema, decoder)
  private val dataFileReader = new CheckedDataFileStream[Any](in, directReader, inspectFraming)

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
  private lazy val decodeWithWriterSchema: Any => T = directReader.prepareWriterDecoder()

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

  // Avro validates and decompresses whole blocks. We own the datum position inside
  // each block, so a failed read never prevents advancing to the next physical block.
  // All iterator views share this state and the prefetched value in Values.
  // The hand-written iterator avoids Iterator.unfold's state and Option per
  // record. Only tryIterator needs a Try. hasNext decodes and next returns it.
  private final class Values extends Iterator[Try[T]] {
    private var ended = false
    private var block: BinaryDecoder = null
    private var remaining = 0L
    private var skipped = 0L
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
      if (skipped > 0) {
        fail(new SkippedDataFileRecordsException(skipped))
        skipped = 0
      } else if (remaining > 0) read()
      else if (block != null && !block.isEnd) {
        // Keep the last successful record, then report surplus bytes before moving on.
        block = null
        fail(new AvroRuntimeException(new IOException("Block read partially, the data may be corrupt")))
      } else {
        block = null
        val found = try {
          if (!dataFileReader.hasNext) false
          else {
            block = dataFileReader.nextBlockDecoder()
            remaining = dataFileReader.getBlockCount
            true
          }
        } catch { case NonFatal(error) =>
          fail(error)
          ended = true
          false
        }
        if (found) read() else ended = true
      }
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
      try {
        val record = directReader.read(null, block)
        remaining -= 1
        record
      } catch { case NonFatal(error) =>
        // The datum boundary is unknown, but nextBlock already consumed and checked
        // this block's payload and sync marker. Report the records we cannot decode.
        skipped = remaining - 1
        remaining = 0
        block = null
        throw (error match {
          case io: IOException => new AvroRuntimeException(io)
          case other => other
        })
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
