package com.sksamuel.avro4s

import java.io.InputStream

import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.file.DataFileStream
import org.apache.avro.generic.GenericData
import org.apache.avro.io.DatumReader

import scala.util.{Failure, Try}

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

  override def iterator: Iterator[T] = new Iterator[T] {
    override def hasNext: Boolean = dataFileReader.hasNext
    override def next(): T = {
      val record = dataFileReader.next
      decode(record)
    }
  }

  override def tryIterator: Iterator[Try[T]] = new Iterator[Try[T]] {
    override def hasNext: Boolean = dataFileReader.hasNext
    override def next(): Try[T] =
      Try(decode(dataFileReader.next)).recoverWith {
        case t: AvroRuntimeException =>
          dataFileReader.nextBlock() // in case of exception, skip to next block
          Failure(t)
      }
  }

  override def close(): Unit = in.close()
}
