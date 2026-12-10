package com.sksamuel.avro4s

import java.io.InputStream

import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.file.DataFileStream
import org.apache.avro.generic.GenericData
import org.apache.avro.io.DatumReader

import scala.util.{Failure, Success, Try}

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
    GenericData.get.createDatumReader(writerSchema.orNull, readerSchema.orNull).asInstanceOf[DatumReader[Any]]

  private val dataFileReader = new DataFileStream[Any](in, datumReader)
  private val decodeT = readerSchema.map(decoder.decode)
  // Without a reader schema, decode with the file's writer schema, prepared once for the stream.
  private lazy val decodeWithWriterSchema = decoder.decode(dataFileReader.getSchema)

  private def decode(record: Any) = decodeT.getOrElse(decodeWithWriterSchema).apply(record)

  // When the input ends, Avro says that there are no more records, even inside a block. But then the
  // records of that block are still to come, so it says yes when it is asked again.
  private def hasRecord: Boolean = dataFileReader.hasNext || {
    if (dataFileReader.hasNext) throw new AvroRuntimeException("The file is likely corrupted or truncated")
    false
  }

  // All iterators of this stream share this one. It ends when the position in the file is lost: after
  // a block that cannot be read, or a record that cannot be read when its block cannot be skipped.
  private val values: Iterator[Try[T]] = Iterator.unfold(false) { lost =>
    if (lost) None
    else Try(hasRecord) match {
      case Success(false) => None
      case Success(true) => Try(dataFileReader.next) match {
        case Success(record) => Some((Try(decode(record)), false))
        // in case of exception, skip to next block. Avro can do that only at the first record of a block.
        case Failure(error) => Some((Failure(error), Try(dataFileReader.nextBlock()).isFailure))
      }
      case Failure(error) => Some((Failure(error), true))
    }
  }

  override def iterator: Iterator[T] = values.map(_.get)

  override def tryIterator: Iterator[Try[T]] = values

  override def close(): Unit = in.close()
}
