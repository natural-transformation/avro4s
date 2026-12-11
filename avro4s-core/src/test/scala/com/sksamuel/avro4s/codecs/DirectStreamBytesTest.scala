package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroOutputStream, DirectStreamWriter, Encoder}
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream

/** `DirectStreamWriter.toBytes`: one record as a byte array, without a stream. */
class DirectStreamBytesTest extends AnyFunSuite with Matchers {
  import DirectEncodeFixtures.*
  import DirectStreamSafetyTest.*

  private def streamBytes[T](schema: Schema, encoder: Encoder[T], value: T): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[T](schema, encoder).to(out).build()
    stream.write(value)
    stream.close()
    out.toByteArray
  }

  test("every call returns a new array with the bytes of a binary stream") {
    val writer = DirectStreamWriter.prepare(outerEncoder, outerSchema)
    // Far below and far above the first size of the scratch array, and small again.
    for (length <- List(1, 100, 5000, 1)) {
      val value = Outer(Inner(length, "x" * length), Some(inner), List.fill(length)(inner), None)
      val expected = streamBytes(outerSchema, outerEncoder, value)
      val first = writer.toBytes(value)
      first shouldBe expected
      java.util.Arrays.fill(first, 0.toByte)
      writer.toBytes(value) shouldBe expected
    }
  }

  test("a record with long strings has all its bytes") {
    val strings = Schema.createArray(Schema.create(Schema.Type.STRING))
    val encoder = Encoder[List[String]]
    val writer = DirectStreamWriter.prepare(encoder, strings)
    for (length <- List(23, 24, 25, 511, 512, 513, 600, 5000); end <- List("", "é")) withClue(s"$length chars and '$end': ") {
      val value = List("first", "x" * length + end, "middle", "y" * length + end, "last")
      writer.toBytes(value) shouldBe streamBytes(strings, encoder, value)
    }
  }

  test("a failed record leaves nothing behind for the next one") {
    val writer = DirectStreamWriter.prepare(stepEncoder, stepSchema)
    val good = Step(7, Command("ok", null))
    for (phase <- List("encode", "write")) {
      val error = new IllegalStateException(phase)
      intercept[IllegalStateException](writer.toBytes(Step(1000000, Command(phase, error)))) shouldBe error
      writer.toBytes(good) shouldBe streamBytes(stepSchema, stepEncoder, good)
    }
  }

  test("an encoder may use the same writer while it encodes") {
    var writer: DirectStreamWriter[Note] = null
    var nested: Array[Byte] = null
    val encoder = noteEncoder(text => if (text == "outer") nested = writer.toBytes(Note(2, Text("nested"))))
    writer = DirectStreamWriter.prepare(encoder, noteSchema)
    val outer = writer.toBytes(Note(1, Text("outer")))
    val plain = noteEncoder(_ => ())
    outer shouldBe streamBytes(noteSchema, plain, Note(1, Text("outer")))
    nested shouldBe streamBytes(noteSchema, plain, Note(2, Text("nested")))
  }
}
