package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.ByteBufferHelper
import com.sksamuel.avro4s.decoders.{ByteStringDecoder, CharSequenceDecoder, UTF8Decoder}
import org.apache.avro.Schema
import org.apache.avro.generic.GenericFixed
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8

class ByteBufferViewTest extends AnyFunSuite with Matchers {
  private val bytesSchema = Schema.create(Schema.Type.BYTES)

  private def views(bytes: Array[Byte]): List[ByteBuffer] = {
    val padded = Array[Byte](99, 98) ++ bytes ++ Array[Byte](97, 96)
    val heap = ByteBuffer.wrap(padded).position(2).limit(2 + bytes.length)
    val slice = ByteBuffer.wrap(padded).position(1).limit(3 + bytes.length).slice()
      .position(1).limit(1 + bytes.length)
    val direct = ByteBuffer.allocateDirect(padded.length).put(padded).flip()
      .position(2).limit(2 + bytes.length)
    List(heap, slice, heap.asReadOnlyBuffer(), direct, direct.asReadOnlyBuffer())
  }

  private def unchanged[A](buffer: ByteBuffer)(read: => A): A = {
    val position = buffer.position()
    val limit = buffer.limit()
    buffer.mark()
    val result = read
    buffer.position() shouldBe position
    buffer.limit() shouldBe limit
    buffer.reset().position() shouldBe position
    result
  }

  test("buffer views expose only their remaining bytes and can be decoded repeatedly") {
    for (bytes <- List(Array.emptyByteArray, Array[Byte](1, 2, 3)); buffer <- views(bytes)) {
      for (_ <- 1 to 2) {
        unchanged(buffer)(ByteBufferHelper.asArray(buffer)).toSeq shouldBe bytes.toSeq
        unchanged(buffer)(Decoder[Array[Byte]].decode(bytesSchema)(buffer)).toSeq shouldBe bytes.toSeq
        unchanged(buffer)(DefaultResolver(buffer, bytesSchema)).asInstanceOf[Array[Byte]].toSeq shouldBe bytes.toSeq
      }
    }
  }

  test("full heap arrays keep their ownership contract while partial and read-only views are copied") {
    val bytes = Array[Byte](1, 2, 3)
    ByteBufferHelper.asArray(ByteBuffer.wrap(bytes)) should be theSameInstanceAs bytes
    for (buffer <- views(bytes)) {
      val decoded = ByteBufferHelper.asArray(buffer)
      decoded(0) = 42
      ByteBufferHelper.asArray(buffer).toSeq shouldBe bytes.toSeq
    }
    val readOnly = ByteBuffer.wrap(bytes).asReadOnlyBuffer()
    ByteBufferHelper.asArray(readOnly)(0) = 42
    bytes.toSeq shouldBe Seq[Byte](1, 2, 3)
  }

  test("string decoders honor all ByteBuffer view boundaries") {
    val text = "hé日"
    for (buffer <- views(text.getBytes(UTF_8))) {
      unchanged(buffer)(Decoder[String].decode(bytesSchema)(buffer)) shouldBe text
      unchanged(buffer)(ByteStringDecoder.decode(bytesSchema)(buffer)) shouldBe text
      unchanged(buffer)(UTF8Decoder.decode(bytesSchema)(buffer)).toString shouldBe text
      unchanged(buffer)(CharSequenceDecoder.decode(bytesSchema)(buffer)).toString shouldBe text
    }
  }

  test("fixed encoders copy the visible range, pad short values and leave the input unchanged") {
    val fixed = Schema.createFixed("Visible", null, null, 4)
    val encode = Encoder[ByteBuffer].encode(fixed)
    for (buffer <- views(Array[Byte](1, 2, 3))) {
      val value = unchanged(buffer)(encode(buffer)).asInstanceOf[GenericFixed]
      value.bytes().toSeq shouldBe Seq[Byte](1, 2, 3, 0)
      value.bytes()(0) = 42
      ByteBufferHelper.asArray(buffer).toSeq shouldBe Seq[Byte](1, 2, 3)
    }
    for (buffer <- views(Array[Byte](1, 2, 3, 4, 5))) {
      unchanged(buffer)(intercept[ArrayIndexOutOfBoundsException](encode(buffer)))
    }
  }

  test("a full heap buffer has no binary input until flipped and can then be read repeatedly") {
    val schema = AvroSchema[Int]
    val buffer = ByteBuffer.allocate(2).put(Array[Byte](2, 4))
    def read() = unchanged(buffer) {
      val in = AvroInputStream.binary[Int].from(buffer).build(schema, schema)
      try in.iterator.toList finally in.close()
    }

    read() shouldBe Nil
    buffer.flip()
    read() shouldBe List(1, 2)
    read() shouldBe List(1, 2)
  }

  test("binary, JSON and container sources read exactly the supplied ByteBuffer view") {
    val schema = AvroSchema[Int]
    for (format <- List(AvroFormat.Binary, AvroFormat.Json, AvroFormat.Data)) {
      val bytes = new ByteArrayOutputStream()
      val output = (format match {
        case AvroFormat.Binary => AvroOutputStream.binary[Int]
        case AvroFormat.Json => AvroOutputStream.json[Int]
        case AvroFormat.Data => AvroOutputStream.data[Int]
      }).to(bytes).build()
      output.write(1)
      output.write(2)
      output.close()
      for (buffer <- views(bytes.toByteArray)) unchanged(buffer) {
        val input = (format match {
          case AvroFormat.Binary => AvroInputStream.binary[Int]
          case AvroFormat.Json => AvroInputStream.json[Int]
          case AvroFormat.Data => AvroInputStream.data[Int]
        }).from(buffer).build(schema, schema)
        try input.iterator.toList shouldBe List(1, 2) finally input.close()
      }
    }
  }
}
