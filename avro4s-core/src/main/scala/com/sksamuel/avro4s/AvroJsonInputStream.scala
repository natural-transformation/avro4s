package com.sksamuel.avro4s

import com.fasterxml.jackson.core.JsonFactory
import org.apache.avro.Schema
import org.apache.avro.generic.GenericDatumReader
import org.apache.avro.io.DecoderFactory

import java.io.InputStream
import java.io.{EOFException, StringWriter}
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Try, Using}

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
  private val decodeT = decoder.decode(readerSchema)

  // Reads one value. Created by the first read, because Avro parses the first token as soon as it
  // creates its decoder, and a malformed first token is to be reported like any later one. A
  // failure is kept: trying again would start in the middle of the malformed input.
  private lazy val reader: Try[() => AnyRef] = Try {
    if (AvroJsonInputStream.holdsValues(writerSchema)) {
      val deserializer = DecoderFactory.get.jsonDecoder(writerSchema, in)
      () => datumReader.read(null, deserializer)
    } else readOneByOne()
  }

  // Avro's decoder finds the end of a value only for a record that holds values. For a record
  // without any it stays where it is, and returns the same record for ever. For other types it
  // looks at what follows, and if that is malformed, the value is lost. So each JSON value is taken
  // from the input here, and read as the only element of an array, up to the end of that array.
  private def readOneByOne(): () => AnyRef = {
    val arraySchema = Schema.createArray(writerSchema)
    val arrayReader = new GenericDatumReader[java.util.List[AnyRef]](arraySchema, Schema.createArray(readerSchema))
    val arrayDecoder = DecoderFactory.get.jsonDecoder(arraySchema, "[]")
    val json = new JsonFactory()
    val parser = json.createParser(in)
    () => {
      if (parser.nextToken() == null) throw new EOFException
      val value = new StringWriter
      Using.resource(json.createGenerator(value))(_.copyCurrentStructureExact(parser))
      arrayReader.read(null, arrayDecoder.configure(s"[$value]")).get(0)
    }
  }

  private def readOne: Try[AnyRef] = reader.flatMap(read => Try(read()))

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

  // True for a record with a value somewhere in it: a field that is not a record, or a record
  // that holds values. A record that contains itself adds none.
  private def holdsValues(schema: Schema, parents: Set[String] = Set.empty): Boolean =
    schema.getType == Schema.Type.RECORD && !parents(schema.getFullName) && schema.getFields.asScala.exists { field =>
      field.schema.getType != Schema.Type.RECORD || holdsValues(field.schema, parents + schema.getFullName)
    }

  def apply[T](in: InputStream, writerSchema: Schema)(using decoder: Decoder[T]): AvroJsonInputStream[T] =
    new AvroJsonInputStream[T](in, writerSchema, writerSchema)
}
