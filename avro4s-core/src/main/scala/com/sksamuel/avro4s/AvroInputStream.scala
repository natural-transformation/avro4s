package com.sksamuel.avro4s

import java.io.{ByteArrayInputStream, File, InputStream}
import java.nio.ByteBuffer
import java.nio.file.{Files, Path, Paths}

import com.sksamuel.avro4s.avroutils.ByteBufferHelper
import org.apache.avro.Schema
import org.apache.avro.io.{BinaryDecoder, DecoderFactory}

import scala.util.Try

trait AvroInputStream[T] extends AutoCloseable {

  /**
    * Closes this stream and any underlying resources.
    */
  def close(): Unit

  /**
    * Returns an iterator for the values of T in the stream.
    */
  def iterator: Iterator[T]

  /**
    * Returns an iterator for values of Try[T], so that any
    * decoding issues are wrapped.
    */
  def tryIterator: Iterator[Try[T]]
}

object AvroInputStream {

  /**
    * Creates a new [[AvroInputStreamBuilder]] that will read from binary
    * encoded files.
    */
  def binary[T: Decoder]: AvroInputStreamBuilder[T] = new AvroInputStreamBuilder[T](AvroFormat.Binary)

  /**
    * Creates a new [[AvroInputStreamBuilder]] that will read from binary
    * encoded files with the schema present.
    */
  def data[T: Decoder]: AvroInputStreamBuilder[T] = new AvroInputStreamBuilder[T](AvroFormat.Data)

  /**
    * Creates a new [[AvroInputStreamBuilder]] that will read from json
    * encoded files.
    */
  def json[T: Decoder]: AvroInputStreamBuilder[T] = new AvroInputStreamBuilder[T](AvroFormat.Json)
}


class AvroInputStreamBuilder[T: Decoder](format: AvroFormat) {
  def from(path: Path): AvroInputStreamBuilderWithSource[T] = from(Files.newInputStream(path))
  def from(path: String): AvroInputStreamBuilderWithSource[T] = from(Paths.get(path))
  def from(file: File): AvroInputStreamBuilderWithSource[T] = from(file.toPath)
  def from(in: InputStream): AvroInputStreamBuilderWithSource[T] = new AvroInputStreamBuilderWithSource(format, in)
  // Every source goes through from(InputStream), so a subclass can hook all of them there.
  def from(bytes: Array[Byte]): AvroInputStreamBuilderWithSource[T] = from(inputStream(bytes))
  def from(buffer: ByteBuffer): AvroInputStreamBuilderWithSource[T] = from(
    inputStream(ByteBufferHelper.asArray(buffer)))

  // Only a binary stream reads its bytes in place. A container file needs the JDK's own class:
  // Avro asks only that exact class, not a subclass, how many bytes are left. Without the
  // answer it does not notice that a file is cut off, or that a block size is corrupt.
  private def inputStream(bytes: Array[Byte]): InputStream =
    if (format == AvroFormat.Binary) new ByteArraySource(bytes) else new ByteArrayInputStream(bytes)
}


class AvroInputStreamBuilderWithSource[T: Decoder](format: AvroFormat, in: InputStream) {

  /**
    * Builds an [[AvroInputStream]] with the specified writer schema, resolving
    * each value to the reader schema with Avro's schema resolution rules.
    */
  def build(writerSchema: Schema, readerSchema: Schema) = format match {
    case AvroFormat.Data => new AvroDataInputStream[T](in, Some(writerSchema), Some(readerSchema))
    case AvroFormat.Binary => in match {
      case source: ByteArraySource =>
        val stream = new AvroBinaryInputStream[T](in, writerSchema, readerSchema, source.arrayDecoder())
        // Only now: a build that fails leaves the bytes for the next one.
        source.markRead()
        stream
      case _ => new AvroBinaryInputStream[T](in, writerSchema, readerSchema)
    }
    case AvroFormat.Json => new AvroJsonInputStream[T](in, writerSchema, readerSchema)
  }

  /**
    * Builds an [[AvroInputStream]] that reads the writer schema present in the file and resolves
    * each value to the given reader schema, usually AvroSchema[T], with Avro's schema resolution
    * rules. Use this to read files written with an older or newer version of T's schema.
    * This method does not work for binary or json formats because those
    * formats do not store the schema.
    */
  def buildWithReaderSchema(readerSchema: Schema) = format match {
    case AvroFormat.Data => new AvroDataInputStream[T](in, None, Some(readerSchema))
    case _ => throw new Avro4sConfigurationException("Must specify a writer schema for binary or json formats")
  }

  /**
    * Builds an [[AvroInputStream]] that uses the schema present in the file.
    * This method does not work for binary or json formats because those
    * formats do not store the schema.
    */
  def build = format match {
    case AvroFormat.Data => new AvroDataInputStream[T](in, None, None)
    case _ => throw new Avro4sConfigurationException("Must specify a schema for binary or json formats")
  }
}

/**
  * A byte array as an input stream. A binary stream reads the array in place,
  * instead of copying it into an 8 KiB read buffer.
  *
  * Complete input gives the same values both ways. Truncated or corrupt input may fail
  * with another exception than from an input stream: in place, a number that is cut off
  * at the end is an EOFException, and the iterator then usually ends. Avro's stream
  * decoder can read on into old bytes of its buffer, and reports an invalid number.
  */
private[avro4s] final class ByteArraySource(bytes: Array[Byte]) extends ByteArrayInputStream(bytes) {

  /** An Avro decoder that reads the bytes not read yet, in place. */
  def arrayDecoder(): BinaryDecoder = DecoderFactory.get().binaryDecoder(buf, pos, count - pos, null)

  /** All bytes now belong to one stream. A second stream of the same builder gets none. */
  def markRead(): Unit = pos = count
}
