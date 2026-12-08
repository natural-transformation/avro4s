package com.sksamuel.avro4s

import org.apache.avro.Schema
import org.apache.avro.generic.GenericDatumReader
import org.apache.avro.io.DecoderFactory

import java.io.InputStream
import java.io.EOFException
import scala.util.{Failure, Try}

/**
  * Reads values of type T from Avro JSON. The JSON is parsed with the writer schema, and resolved
  * to the reader schema using Avro's schema resolution rules.
  */
final case class AvroJsonInputStream[T](in: InputStream,
                                        writerSchema: Schema,
                                        readerSchema: Schema)
                                       (using decoder: Decoder[T]) extends AvroInputStream[T] {

  def this(in: InputStream, writerSchema: Schema)(using decoder: Decoder[T]) = this(in, writerSchema, writerSchema)

  private val datumReader = new GenericDatumReader[AnyRef](writerSchema, readerSchema)
  private val deserializer = DecoderFactory.get.jsonDecoder(writerSchema, in)
  private val decodeT = decoder.decode(readerSchema)

  private def readOne = Try {
    datumReader.read(null, deserializer)
  }

  // Reads until the end of the input. A failure other than the end of input, such as malformed
  // JSON or a writer schema that cannot be resolved to the reader schema, is returned and ends
  // the reads, because the position in the input is unknown after it.
  private def reads: Iterator[Try[AnyRef]] = new Iterator[Try[AnyRef]] {
    private var done = false
    private var lookahead: Try[AnyRef] = null

    override def hasNext: Boolean = {
      if (lookahead == null && !done) {
        readOne match {
          case Failure(_: EOFException) => done = true
          case failure @ Failure(_) => lookahead = failure; done = true
          case success => lookahead = success
        }
      }
      lookahead != null
    }

    override def next(): Try[AnyRef] = {
      if (!hasNext) throw new NoSuchElementException("end of Avro JSON input")
      val result = lookahead
      lookahead = null
      result
    }
  }

  def iterator: Iterator[T] = reads.map(record => decodeT.apply(record.get))

  def tryIterator: Iterator[Try[T]] = reads.map(_.map(decodeT.apply(_)))

  def singleEntity: Try[T] = readOne.map(decodeT.apply(_))

  override def close(): Unit = in.close()
}


object AvroJsonInputStream {
  def apply[T](in: InputStream, writerSchema: Schema)(using decoder: Decoder[T]): AvroJsonInputStream[T] =
    new AvroJsonInputStream[T](in, writerSchema, writerSchema)
}
