package com.sksamuel.avro4s

import com.fasterxml.jackson.core.JsonFactory
import com.sksamuel.avro4s.decoders.FieldSchemas
import org.apache.avro.Schema
import org.apache.avro.generic.{GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.{DecoderFactory, EncoderFactory}

import java.io.{ByteArrayOutputStream, EOFException, FilterInputStream, IOException, InputStream, StringWriter}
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

  FieldSchemas.misread(writerSchema, readerSchema).foreach { (written, read) =>
    throw new Avro4sConfigurationException(
      s"Values written as $written would be read wrong as $read. Use the same logical type in the reader schema, " +
        "or pass the writer schema as the reader schema too")
  }

  // Avro would resolve a value while it reads it, and a value that cannot be resolved would leave
  // the position in the middle of it. So values are read as they were written, and resolved later.
  private val sameSchemas = writerSchema == readerSchema
  private val readSchema = if (sameSchemas) readerSchema else writerSchema
  private val resolve: AnyRef => AnyRef =
    if (sameSchemas) identity else AvroJsonInputStream.resolver(writerSchema, readerSchema)

  private val datumReader = new GenericDatumReader[AnyRef](writerSchema, readSchema)
  private val decodeT = decoder.decode(readerSchema)

  // An EOFException of the input, for example from a gzip file that was cut off, is an error. Avro
  // throws the same exception at the end of the input, so this one becomes another.
  private val source: InputStream = new FilterInputStream(in) {
    override def read(): Int = checked(super.read())
    override def read(bytes: Array[Byte], offset: Int, length: Int): Int = checked(super.read(bytes, offset, length))
    private def checked(read: => Int): Int =
      try read catch { case ex: EOFException => throw new IOException("The input is cut off", ex) }
  }

  // Reads one value. Created by the first read, because Avro parses the first token as soon as it
  // creates its decoder, and a malformed first token is to be reported like any later one. A
  // failure is kept: trying again would start in the middle of the malformed input.
  private lazy val reader: Try[() => AnyRef] = Try {
    if (writerSchema.getType == Schema.Type.RECORD && AvroJsonInputStream.endsWithValue(writerSchema)) {
      val deserializer = DecoderFactory.get.jsonDecoder(writerSchema, source)
      () => datumReader.read(null, deserializer)
    } else readOneByOne()
  }

  // Avro's decoder finds the end of a value only for a record that ends with a value. It does not
  // read a record without values at the end, or at all, and returns an empty record for ever. For
  // other types it looks at what follows, and if that is malformed, the value is lost. So each JSON
  // value is taken from the input here, and read as the only element of an array, up to its end.
  private def readOneByOne(): () => AnyRef = {
    val arraySchema = Schema.createArray(writerSchema)
    val arrayReader = new GenericDatumReader[java.util.List[AnyRef]](arraySchema, Schema.createArray(readSchema))
    val arrayDecoder = DecoderFactory.get.jsonDecoder(arraySchema, "[]")
    val json = new JsonFactory()
    val parser = json.createParser(source)
    () => {
      if (parser.nextToken() == null) throw new EOFException
      val value = new StringWriter
      Using.resource(json.createGenerator(value))(_.copyCurrentStructure(parser))
      arrayReader.read(null, arrayDecoder.configure(s"[$value]")).get(0)
    }
  }

  private def readOne: Try[AnyRef] = reader.flatMap(read => Try(read()))

  // Reads until the end of the input. A failure other than the end of input, such as malformed
  // JSON, is returned and ends the reads, because the position in the input is unknown after it.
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

  private def decode(value: AnyRef): T = decodeT(resolve(value))

  def iterator: Iterator[T] = reads.map(value => decode(value.get))

  def tryIterator: Iterator[Try[T]] = reads.map(_.map(decode))

  def singleEntity: Try[T] = readOne.map(decode)

  override def close(): Unit = in.close()
}


object AvroJsonInputStream {

  // True when the last thing in a value of this schema is never a record without values. A record
  // inside itself ends like the record around it.
  private def endsWithValue(schema: Schema, parents: Set[String] = Set.empty): Boolean = schema.getType match {
    case Schema.Type.RECORD =>
      val name = schema.getFullName
      parents(name) || schema.getFields.asScala.lastOption.exists(field => endsWithValue(field.schema, parents + name))
    case Schema.Type.UNION => schema.getTypes.asScala.forall(endsWithValue(_, parents))
    case _ => true
  }

  // Resolves a value of the writer schema to the reader schema, by writing and reading it in memory.
  private def resolver(writerSchema: Schema, readerSchema: Schema): AnyRef => AnyRef = {
    val writer = new GenericDatumWriter[AnyRef](writerSchema)
    val reader = new GenericDatumReader[AnyRef](writerSchema, readerSchema)
    value => {
      val bytes = new ByteArrayOutputStream()
      val encoder = EncoderFactory.get.directBinaryEncoder(bytes, null)
      writer.write(value, encoder)
      reader.read(null, DecoderFactory.get.binaryDecoder(bytes.toByteArray, null))
    }
  }

  def apply[T](in: InputStream, writerSchema: Schema)(using decoder: Decoder[T]): AvroJsonInputStream[T] =
    new AvroJsonInputStream[T](in, writerSchema, writerSchema)
}
