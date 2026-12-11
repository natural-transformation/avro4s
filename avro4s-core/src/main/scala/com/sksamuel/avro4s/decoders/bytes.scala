package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.avroutils.ByteBufferHelper
import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder}
import com.sksamuel.avro4s.{DirectReader, GenericValueReader}
import org.apache.avro.Schema

import java.nio.ByteBuffer

trait ByteDecoders:
  given Decoder[Array[Byte]] = ArrayByteDecoder
  given Decoder[ByteBuffer] = ByteBufferDecoder
  given Decoder[List[Byte]] = ArrayByteDecoder.map(_.toList)
  given Decoder[Seq[Byte]] = ArrayByteDecoder.map(_.toList)
  given Decoder[Vector[Byte]] = ArrayByteDecoder.map(_.toVector)

/**
  * A [[Decoder]] for byte arrays that accepts any compatible type regardless of schema.
  */
object ArrayByteDecoder extends Decoder[Array[Byte]] :
  override def decode(schema: Schema): Any => Array[Byte] = { value =>
    value match {
      case buffer: ByteBuffer => ByteBufferHelper.asArray(buffer)
      case array: Array[Byte] => array
      case fixed: org.apache.avro.generic.GenericFixed => fixed.bytes
      case _ => throw new Avro4sDecodingException(s"ArrayByteDecoder cannot decode '$value'", value)
    }
  }

  // A FIXED datum is a GenericData.Fixed on the generic path, and its byte array is returned.
  // A BYTES datum is a ByteBuffer whose whole backing array is returned. Both arrays are fresh.
  override def directReader(schema: Schema): DirectReader[Array[Byte]] =
    if (DirectReader.isPlain(schema, Schema.Type.FIXED)) DirectBytes.fixed(schema)
    else if (DirectReader.isPlain(schema, Schema.Type.BYTES)) DirectReader.of(GenericValueReader.readByteArray)
    else super.directReader(schema)

object ByteBufferDecoder extends Decoder[ByteBuffer] :
  override def decode(schema: Schema): Any => ByteBuffer = { value =>
    value match {
      case buffer: ByteBuffer => buffer
      case array: Array[Byte] => ByteBuffer.wrap(array)
      case fixed: org.apache.avro.generic.GenericFixed => ByteBuffer.wrap(fixed.bytes)
      case _ => throw new Avro4sDecodingException(s"ByteBufferDecoder cannot decode '$value'", value)
    }
  }

  // BYTES: the generic path returns the fresh ByteBuffer that readBytes(null) allocates,
  // and so does this reader. FIXED: the generic path wraps the fresh bytes of its Fixed.
  override def directReader(schema: Schema): DirectReader[ByteBuffer] =
    if (DirectReader.isPlain(schema, Schema.Type.BYTES)) DirectReader.of(_.readBytes(null))
    else if (DirectReader.isPlain(schema, Schema.Type.FIXED)) DirectReader.mapped(DirectBytes.fixed(schema), ByteBuffer.wrap)
    else super.directReader(schema)

/**
  * A Strict [[Decoder]] for byte arays that only works if the schema is FIXED.
  */
object FixedByteArrayDecoder extends Decoder[Array[Byte]] :
  override def decode(schema: Schema): Any => Array[Byte] =
    require(schema.getType == Schema.Type.FIXED, {
      s"Fixed byte array decoder only supports schema type FIXED, got $schema"
    })
    { value =>
      value match {
        case fixed: org.apache.avro.generic.GenericFixed => fixed.bytes
        case _ => throw new Avro4sDecodingException(s"FixedByteArrayDecoder cannot decode '$value'", value)
      }
    }

  override def directReader(schema: Schema): DirectReader[Array[Byte]] =
    if (DirectReader.isPlain(schema, Schema.Type.FIXED)) DirectBytes.fixed(schema)
    else super.directReader(schema)

private object DirectBytes:
  /** Reads the fixed bytes into a fresh array, without the GenericData.Fixed wrapper. */
  def fixed(schema: Schema): DirectReader[Array[Byte]] =
    val size = schema.getFixedSize
    DirectReader.of { in =>
      val bytes = new Array[Byte](size)
      in.readFixed(bytes, 0, size)
      bytes
    }