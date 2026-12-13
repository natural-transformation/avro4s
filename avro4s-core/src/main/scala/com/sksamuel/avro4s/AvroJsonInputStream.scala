package com.sksamuel.avro4s

import com.sksamuel.avro4s.decoders.FieldSchemas
import org.apache.avro.Schema
import org.apache.avro.io.DecoderFactory

import java.io.{EOFException, InputStream}
import scala.util.{Failure, Success, Try}

/**
  * Reads values of type T from Avro JSON. The JSON is parsed with the writer schema, and resolved
  * to the reader schema using Avro's schema resolution rules.
  *
  * Each JSON value is taken from the input up to its end, and only then read by Avro. So a value that
  * Avro cannot read is one failure, and the values after it are still read. Malformed JSON is one
  * failure as well, and ends the stream, because the position in the input is unknown after it.
  */
final case class AvroJsonInputStream[T] private (in: InputStream, writerSchema: Schema)
                                                (decoder: Decoder[T], explicitReader: Option[Schema])
  extends AvroInputStream[T] {

  // Keep the 5.3.0 two-field product and extractor. With the two-argument
  // constructor the reader follows the writer, including when it is copied.
  def this(in: InputStream, writerSchema: Schema)(using decoder: Decoder[T]) =
    this(in, writerSchema)(decoder, None)

  def this(in: InputStream, writerSchema: Schema, readerSchema: Schema)(using decoder: Decoder[T]) =
    this(in, writerSchema)(decoder, Some(readerSchema))

  val readerSchema: Schema = explicitReader.getOrElse(writerSchema)

  // Match the private constructor so Scala does not generate another copy
  // with conflicting defaults. The public overloads keep both JVM signatures.
  private def copy[U](in: InputStream, writerSchema: Schema)(decoder: Decoder[U], reader: Option[Schema]): AvroJsonInputStream[U] =
    new AvroJsonInputStream[U](in, writerSchema)(decoder, reader)

  def copy[U](in: InputStream, writerSchema: Schema)
             (using decoder: Decoder[U]): AvroJsonInputStream[U] =
    copy[U](in, writerSchema)(decoder, explicitReader)

  def copy[U](in: InputStream = this.in, writerSchema: Schema = this.writerSchema, readerSchema: Schema = explicitReader.orNull)
             (using decoder: Decoder[U]): AvroJsonInputStream[U] =
    copy[U](in, writerSchema)(decoder, Option(readerSchema))

  FieldSchemas.requireCompatibleUnits(writerSchema, readerSchema)

  private val jsonValues = new JsonValues(in, writerSchema)
  private val decodeT = decoder.decode(readerSchema)

  private val arraySchema = Schema.createArray(writerSchema)
  private val jsonDecoder = DecoderFactory.get.jsonDecoder(arraySchema, "")
  private val datumReader =
    ReleasingData.createDatumReader(arraySchema, Schema.createArray(readerSchema))
      .asInstanceOf[org.apache.avro.io.DatumReader[java.util.List[AnyRef]]]

  // Avro does not look at the end of a value, and reads nothing at all for a record without values.
  // As the only element of an array, a value must be there and be complete.
  private def read(json: String): T = decodeT(datumReader.read(null, jsonDecoder.configure(s"[$json]")).get(0))

  // All iterators of this stream share this one, so that a value one of them looked at is not lost.
  private val values: Iterator[Try[T]] = Iterator.unfold(false) { malformed =>
    if (malformed) None
    else Try(jsonValues.next()) match {
      case Success(json) => json.map(value => (Try(read(value)), false))
      case Failure(error) => Some((Failure(error), true))
    }
  }

  def iterator: Iterator[T] = values.map(_.get)

  def tryIterator: Iterator[Try[T]] = values

  def singleEntity: Try[T] = values.nextOption().getOrElse(Failure(new EOFException))

  override def close(): Unit = in.close()
}


object AvroJsonInputStream {

  def apply[T](in: InputStream, writerSchema: Schema)(using decoder: Decoder[T]): AvroJsonInputStream[T] =
    new AvroJsonInputStream[T](in, writerSchema)(using decoder)

  def apply[T](in: InputStream, writerSchema: Schema, readerSchema: Schema)(using decoder: Decoder[T]): AvroJsonInputStream[T] =
    new AvroJsonInputStream[T](in, writerSchema, readerSchema)
}
