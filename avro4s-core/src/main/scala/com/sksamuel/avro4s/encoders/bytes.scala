package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.avroutils.ByteBufferHelper
import com.sksamuel.avro4s.{Avro4sConfigurationException, DirectWriter, Encoder}
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData

import java.nio.ByteBuffer

trait ByteIterableEncoders:
  given Encoder[ByteBuffer] = ByteBufferEncoder
  given Encoder[Array[Byte]] = ByteArrayEncoder
  val IterableByteEncoder: Encoder[Iterable[Byte]] = ByteArrayEncoder.contramap(_.toArray)
  // Copies the list into an array of the exact size, without the growing builder of toArray.
  given Encoder[List[Byte]] = ByteArrayEncoder.contramap(listToArray)
  given Encoder[Vector[Byte]] = IterableByteEncoder.contramap(_.toIterable)
  given Encoder[Seq[Byte]] = IterableByteEncoder.contramap(_.toIterable)

private def listToArray(list: List[Byte]): Array[Byte] = {
  val array = new Array[Byte](list.length)
  var rest = list
  var i = 0
  while (rest.nonEmpty) {
    array(i) = rest.head
    rest = rest.tail
    i += 1
  }
  array
}

object ByteBufferEncoder extends Encoder[ByteBuffer] :
  override def encode(schema: Schema): ByteBuffer => AnyRef = {
    schema.getType match {
      case Schema.Type.BYTES => identity
      case Schema.Type.FIXED => FixedByteBufferEncoder.encode(schema)
      case _ => throw new Avro4sConfigurationException(
        s"ByteBufferEncoder doesn't support schema type ${schema.getType}")
    }
  }

  override def directWriter(schema: Schema): DirectWriter[ByteBuffer] = {
    // encode validates the schema with the generic path's error and prepares the FIXED conversion.
    val encodeFn = encode(schema)
    if (schema.getType == Schema.Type.BYTES) new ByteBufferDirectWriter(this, schema)
    else new EncodedFixedDirectWriter(encodeFn, schema)
  }

object ByteArrayEncoder extends Encoder[Array[Byte]] :
  override def encode(schema: Schema): Array[Byte] => AnyRef = {
    schema.getType match {
      case Schema.Type.BYTES => { bytes => ByteBuffer.wrap(bytes) }
      case Schema.Type.FIXED => FixedByteArrayEncoder.encode(schema)
      case _ => throw new Avro4sConfigurationException(
        s"ByteArrayEncoder doesn't support schema type ${schema.getType}")
    }
  }

  override def directWriter(schema: Schema): DirectWriter[Array[Byte]] = {
    // encode validates the schema with the generic path's error and prepares the FIXED conversion.
    val encodeFn = encode(schema)
    if (schema.getType == Schema.Type.BYTES) ByteArrayDirectWriter
    else new EncodedFixedDirectWriter(encodeFn, schema)
  }

// The fixed encoders below build the GenericData.Fixed around their fresh array.
// GenericData.createFixed(null, array, schema) made a Fixed with its own array and
// copied the fresh one into it. The result has the same class, schema and bytes.
object FixedByteBufferEncoder extends Encoder[ByteBuffer] {
  override def encode(schema: Schema): ByteBuffer => AnyRef = { value =>
    val array = new Array[Byte](schema.getFixedSize)
    val bbArray = ByteBufferHelper.asArray(value)
    System.arraycopy(bbArray, 0, array, 0, bbArray.length)
    new GenericData.Fixed(schema, array)
  }
}

object FixedByteArrayEncoder extends Encoder[Array[Byte]] {
  override def encode(schema: Schema): Array[Byte] => AnyRef = { value =>
    val array = new Array[Byte](schema.getFixedSize)
    System.arraycopy(value, 0, array, 0, value.length)
    new GenericData.Fixed(schema, array)
  }
}