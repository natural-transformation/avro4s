package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.{CharSequenceDecoder, UTF8Decoder, ZeroPaddedStringDecoder}
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

class StringDecoderCompatibilityTest extends AnyFunSuite with Matchers {
  import DirectDecodeSupport.*

  private val fixed = SchemaBuilder.fixed("Text").size(8)

  test("fixed strings retain padding by default and remove it only with the opt-in decoder") {
    for (text <- List("", "abc", "é", "日本", "12345678", "a\u0000b", "a\u0000")) {
      val bytes = write(Encoder[String], fixed, text)
      val legacy = generic(Decoder[String], fixed, bytes)
      legacy.length shouldBe text.length + 8 - text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
      direct(Decoder[String], fixed, bytes) shouldBe legacy
      val expected = text.reverse.dropWhile(_ == 0).reverse
      generic(ZeroPaddedStringDecoder, fixed, bytes) shouldBe expected
      direct(ZeroPaddedStringDecoder, fixed, bytes) shouldBe expected
    }
  }

  test("padding removal preserves internal NULs and does not trim STRING or BYTES schemas") {
    val value = "a\u0000b\u0000"
    for (schema <- List(Schema.create(Schema.Type.STRING), Schema.create(Schema.Type.BYTES))) {
      val bytes = write(Encoder[String], schema, value)
      generic(ZeroPaddedStringDecoder, schema, bytes) shouldBe value
      direct(ZeroPaddedStringDecoder, schema, bytes) shouldBe value
    }
  }

  test("padding removal does not mutate the fixed value or change malformed UTF-8 decoding") {
    val bytes = Array[Byte](0xc3.toByte, 0x28, 0, 0, 0, 0, 0, 0)
    val value = new GenericData.Fixed(fixed, bytes)
    val before = bytes.clone()
    ZeroPaddedStringDecoder.decode(fixed)(value) shouldBe "�("
    bytes shouldBe before
  }

  test("UTF8 and CharSequence decoders identify unsupported values including null") {
    val schema = Schema.create(Schema.Type.STRING)
    for ((name, decoder) <- List("UTF8Decoder" -> UTF8Decoder, "CharSequenceDecoder" -> CharSequenceDecoder);
         value <- List[Any](null, 42, true, new Object)) {
      val error = intercept[Avro4sDecodingException](decoder.decode(schema)(value))
      error.getMessage should include(name)
      error.getMessage should include(if (value == null) "null" else value.getClass.getName)
      error.value shouldBe value
    }
  }

  test("unsupported scalar schemas report the same decoding error on binary reads") {
    val schema = Schema.create(Schema.Type.INT)
    val bytes = binaryOf(schema, 42)
    for (decoder <- List(UTF8Decoder, CharSequenceDecoder)) {
      val expected = intercept[Avro4sDecodingException](generic(decoder, schema, bytes))
      intercept[Avro4sDecodingException](direct(decoder, schema, bytes)).getMessage shouldBe expected.getMessage
    }
  }
}
