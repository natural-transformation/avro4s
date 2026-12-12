package com.sksamuel.avro4s

import com.sksamuel.avro4s.decoders.FieldSchemas
import org.apache.avro.Schema
import org.apache.avro.generic.GenericDatumReader
import org.apache.avro.io.{BinaryDecoder, DecoderFactory}

import java.io.InputStream
import scala.util.Try

/**
  * An implementation of [[AvroInputStream]] that reads values of type T
  * written as binary data.
  *
  * In avro, binary encodings do not include the schema. Therefore, this
  * input stream requires that the user provide the schema.
  *
  * A [[Decoder]] must be provided (usually implicitly) that will marshall
  * avro records into instances of type T.
  *
  * @param in           the input stream to read from
  * @param writerSchema the schema that was used to write the data
  * @param avroDecoder  the Avro decoder that reads `in`, or reads in place the array that `in` wraps
  * @param decoder      a mapping from the base avro type to an instance of T
  * @see https://avro.apache.org/docs/current/spec.html#binary_encoding
  */
class AvroBinaryInputStream[T] private[avro4s](in: InputStream,
                                               writerSchema: Schema,
                                               readerSchema: Schema,
                                               avroDecoder: BinaryDecoder)
                                              (using decoder: Decoder[T]) extends AvroInputStream[T] {

  /** Reads `in` through Avro's buffered binary decoder. */
  def this(in: InputStream, writerSchema: Schema, readerSchema: Schema)(using decoder: Decoder[T]) =
    this(in, writerSchema, readerSchema, DecoderFactory.get().binaryDecoder(in, null))

  // Reads T straight from the bytes when the schemas are equal. Null means the generic path.
  // It takes the place of the decode function: the decoder is prepared once per stream,
  // and a failure fails this constructor.
  private val directReader: DirectReader[T] =
    if (DirectStreamReading.applies(writerSchema, readerSchema)) decoder.directReader(readerSchema) else null

  // The generic reader and decode function, built only for the generic path.
  private val datumReader =
    if (directReader != null) null
    else {
      FieldSchemas.requireCompatibleUnits(writerSchema, readerSchema)
      new GenericDatumReader[Any](writerSchema, readerSchema, ReleasingData)
    }
  private val decodeT = if (directReader != null) null else decoder.decode(readerSchema)

  private def hasNextValue: Boolean = !avroDecoder.isEnd

  private def nextValue(): T =
    if (directReader != null) DirectStreamReading.read(directReader, avroDecoder)
    else decodeT(datumReader.read(null, avroDecoder))

  /**
    * Returns an iterator for the values of T in the stream.
    */
  override def iterator: Iterator[T] = new Iterator[T] {
    override def hasNext: Boolean = hasNextValue
    override def next(): T = nextValue()
  }

  /**
    * Returns an iterator for values of Try[T], so that any
    * decoding issues are wrapped.
    */
  override def tryIterator: Iterator[Try[T]] = new Iterator[Try[T]] {
    var last: Option[Try[T]] = None

    override def hasNext: Boolean = hasNextValue && last.fold(true)(_.isSuccess)

    override def next(): Try[T] = {
      val next = Try(nextValue())
      last = Option(next)
      next
    }
  }

  override def close(): Unit = in.close()
}
