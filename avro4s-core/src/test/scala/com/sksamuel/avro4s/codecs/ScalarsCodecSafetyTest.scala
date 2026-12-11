package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.UuidText
import com.sksamuel.avro4s.decoders.StrictStringDecoder
import org.apache.avro.generic.{GenericData, GenericFixed}
import org.apache.avro.util.Utf8
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.UUID
import scala.util.{Random, Try}

/**
  * Pins the behaviour of the string, UUID and byte codecs that avoid intermediate
  * allocations. Each test compares the codec with the code it replaced.
  */
class ScalarsCodecSafetyTest extends AnyFunSuite with Matchers {

  private val random = new Random(20261208L)

  private def uuids: Seq[UUID] =
    Seq(new UUID(0L, 0L), new UUID(-1L, -1L), new UUID(Long.MinValue, Long.MaxValue),
      UUID.fromString("123e4567-e89b-12d3-a456-426614174000")) ++
      Seq.fill(500)(new UUID(random.nextLong(), random.nextLong()))

  private def bytesOf(utf8: Utf8): Seq[Byte] = utf8.getBytes.take(utf8.getByteLength).toSeq

  test("UUID encoding gives a Utf8 with the bytes of uuid.toString") {
    val encode = Encoder[UUID].encode(AvroSchema[UUID])
    uuids.foreach { uuid =>
      val encoded = encode(uuid)
      encoded shouldBe a[Utf8]
      val utf8 = encoded.asInstanceOf[Utf8]
      bytesOf(utf8) shouldBe uuid.toString.getBytes(StandardCharsets.UTF_8).toSeq
      utf8 shouldBe new Utf8(uuid.toString)
      utf8.toString shouldBe uuid.toString
    }
  }

  test("UUID decoding of Utf8 matches UUID.fromString, in lower and upper case") {
    val decode = Decoder[UUID].decode(AvroSchema[UUID])
    uuids.foreach { uuid =>
      val text = uuid.toString
      decode(new Utf8(text.getBytes(StandardCharsets.UTF_8))) shouldBe uuid
      decode(new Utf8(text.toUpperCase.getBytes(StandardCharsets.UTF_8))) shouldBe UUID.fromString(text.toUpperCase)
      decode(text) shouldBe uuid
    }
  }

  /**
    * Reuses a Utf8 for a shorter text, as Avro's BinaryDecoder.readString(old) does: it sets the
    * length and overwrites the first bytes. The rest of the old text stays behind the length.
    */
  private def reuse(utf8: Utf8, text: String): Utf8 = {
    val bytes = text.getBytes(StandardCharsets.UTF_8)
    utf8.setByteLength(bytes.length)
    System.arraycopy(bytes, 0, utf8.getBytes, 0, bytes.length)
    utf8.getBytes.length should be > utf8.getByteLength
    utf8
  }

  test("UUID decoding reads only the used bytes of a reused Utf8") {
    val decode = Decoder[UUID].decode(AvroSchema[UUID])
    val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
    decode(reuse(new Utf8("x" * 80), uuid.toString)) shouldBe uuid

    // The old text behind a shorter one is itself a valid UUID. It must not complete the new text.
    def oldUuid = new Utf8("0f8fad5b-d9cb-469f-a165-70867728950e".getBytes(StandardCharsets.UTF_8))
    val short = "0f8fad5b-d9cb-469f-a165-7086"
    decode(reuse(oldUuid, short)) shouldBe UUID.fromString(short)
    intercept[IllegalArgumentException](decode(reuse(oldUuid, "deadbeef"))).getMessage shouldBe
      intercept[IllegalArgumentException](UUID.fromString("deadbeef")).getMessage
  }

  test("UUID decoding keeps the lenient forms and the errors of UUID.fromString") {
    val decode = Decoder[UUID].decode(AvroSchema[UUID])
    decode(new Utf8("1-2-3-4-5")) shouldBe UUID.fromString("1-2-3-4-5")
    val malformed = Seq("", "not a uuid", "123e4567-e89b-12d3-a456-42661417400g",
      "123e4567+e89b-12d3-a456-426614174000", "123e4567-e89b-12d3-a456-4266141740000", "é" * 18)
    malformed.foreach { text =>
      val expected = Try(UUID.fromString(text)).failed.get
      val actual = Try(decode(new Utf8(text))).failed.get
      actual.getClass shouldBe expected.getClass
      actual.getMessage shouldBe expected.getMessage
    }
  }

  test("UUID decoding accepts the other inputs of the string decoder") {
    val decode = Decoder[UUID].decode(AvroSchema[UUID])
    val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
    val bytes = uuid.toString.getBytes(StandardCharsets.UTF_8)
    decode(bytes) shouldBe uuid
    decode(ByteBuffer.wrap(bytes)) shouldBe uuid
    decode(new GenericData.Fixed(SchemaBuilder.fixed("U").size(36), bytes)) shouldBe uuid
    decode(new java.lang.StringBuilder(uuid.toString)) shouldBe uuid
    an[Avro4sDecodingException] should be thrownBy decode(java.lang.Integer.valueOf(1))
  }

  test("the UUID fast parser takes the canonical form, and needs no fallback for it") {
    uuids.foreach { uuid =>
      for (text <- Seq(uuid.toString, uuid.toString.toUpperCase))
        UuidText.parseOrNull(text.getBytes(StandardCharsets.UTF_8), UuidText.Length) shouldBe uuid
    }
  }

  test("the UUID fast parser accepts only what UUID.fromString accepts, with the same value") {
    var accepted = 0
    val alphabet = "0123456789abcdefABCDEF-gxZ +_é\u0000"
    for (_ <- 1 to 5000) {
      val chars = uuids(random.nextInt(uuids.size)).toString.toCharArray
      val position = random.nextInt(chars.length)
      chars(position) = alphabet.charAt(random.nextInt(alphabet.length))
      val bytes = new String(chars).getBytes(StandardCharsets.UTF_8)
      val fast = UuidText.parseOrNull(bytes, bytes.length)
      val expected = Try(UUID.fromString(new String(chars)))
      if (fast != null) {
        accepted += 1
        expected.get shouldBe fast
      }
    }
    accepted should be > 0
  }

  test("strings decoded from bytes, buffers and fixed match new Utf8(bytes).toString") {
    val decode = Decoder[String].decode(AvroSchema[String])
    Seq("", "plain", "naïve ☃ 😀", "a\u0000b").foreach { text =>
      val bytes = text.getBytes(StandardCharsets.UTF_8)
      val expected = new Utf8(bytes).toString
      decode(bytes) shouldBe expected
      decode(ByteBuffer.wrap(bytes)) shouldBe expected
      decode(new GenericData.Fixed(SchemaBuilder.fixed("S").size(math.max(1, bytes.length)), bytes)) shouldBe expected
      StrictStringDecoder.decode(SchemaBuilder.builder.bytesType)(bytes) shouldBe expected
    }
    // Invalid UTF-8 is replaced, as Utf8.toString does.
    val invalid = Array[Byte](0x61, 0xc3.toByte, 0x28)
    decode(invalid) shouldBe new Utf8(invalid).toString
  }

  // A reference implementation of the fixed string encoder.
  private def oldFixedString(string: String, schema: Schema): GenericData.Fixed = {
    val bytes = string.getBytes(StandardCharsets.UTF_8)
    if (bytes.length > schema.getFixedSize)
      throw new Avro4sEncodingException(s"Cannot write string with ${bytes.length} bytes to fixed type of size ${schema.getFixedSize}")
    GenericData.get.createFixed(null, ByteBuffer.allocate(schema.getFixedSize).put(bytes).array(), schema).asInstanceOf[GenericData.Fixed]
  }

  test("fixed strings keep their bytes, class, schema and errors") {
    val schema = SchemaBuilder.fixed("FixedString").size(8)
    val encode = Encoder[String].encode(schema)
    Seq("", "abc", "12345678", "é", "ééé", "☃☃", "\u0000\u007f").foreach { text =>
      val encoded = encode(text)
      encoded.getClass shouldBe classOf[GenericData.Fixed]
      encoded shouldBe oldFixedString(text, schema)
      encoded.asInstanceOf[GenericFixed].bytes().toSeq shouldBe oldFixedString(text, schema).bytes().toSeq
      encoded.asInstanceOf[GenericFixed].getSchema shouldBe schema
    }
    Seq("123456789", "éééée", "abcdefg☃").foreach { text =>
      val expected = Try(oldFixedString(text, schema)).failed.get
      val actual = Try(encode(text)).failed.get
      actual.getClass shouldBe expected.getClass
      actual.getMessage shouldBe expected.getMessage
    }
  }

  test("fixed byte arrays and buffers keep their bytes, class and errors") {
    val schema = SchemaBuilder.fixed("FixedBytes").size(4)
    val encodeArray = Encoder[Array[Byte]].encode(schema)
    val encodeBuffer = Encoder[ByteBuffer].encode(schema)
    Seq(Array[Byte](), Array[Byte](1, 2), Array[Byte](1, 2, 3, 4)).foreach { bytes =>
      val expected = GenericData.get.createFixed(null, java.util.Arrays.copyOf(bytes, 4), schema)
      val fromArray = encodeArray(bytes)
      val fromBuffer = encodeBuffer(ByteBuffer.wrap(bytes))
      fromArray.getClass shouldBe classOf[GenericData.Fixed]
      fromBuffer.getClass shouldBe classOf[GenericData.Fixed]
      fromArray shouldBe expected
      fromBuffer shouldBe expected
      fromArray.asInstanceOf[GenericFixed].bytes() should not be theSameInstanceAs(bytes)
    }
    an[ArrayIndexOutOfBoundsException] should be thrownBy encodeArray(Array[Byte](1, 2, 3, 4, 5))
    an[ArrayIndexOutOfBoundsException] should be thrownBy encodeBuffer(ByteBuffer.wrap(Array[Byte](1, 2, 3, 4, 5)))
  }

  test("byte lists round trip through buffers and fixed") {
    val bytesSchema = AvroSchema[List[Byte]]
    val encode = Encoder[List[Byte]].encode(bytesSchema)
    val decode = Decoder[List[Byte]].decode(bytesSchema)
    Seq(Nil, List[Byte](1), List[Byte](-128, 0, 127, 5, 5)).foreach { list =>
      val encoded = encode(list)
      encoded shouldBe ByteBuffer.wrap(list.toArray)
      decode(encoded) shouldBe list
      decode(list.toArray) shouldBe list
    }
    val fixedSchema = SchemaBuilder.fixed("FixedList").size(3)
    Encoder[List[Byte]].encode(fixedSchema)(List[Byte](7, 8)) shouldBe
      GenericData.get.createFixed(null, Array[Byte](7, 8, 0), fixedSchema)
  }
}
