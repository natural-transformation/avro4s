package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream

object DerivedEnumSafetyTest {
  enum Shape {
    case Point
    case Disc(radius: Int)
  }
  case class Drawing(shape: Shape = Shape.Disc(2))
  @AvroEnumDefault("Ready")
  enum State {
    case Empty
    @AvroName("READY") @AvroSortPriority(10) case Ready
  }
  case class Message(id: Int, state: State = State.Ready, previous: Option[State] = Some(State.Ready))
}

class DerivedEnumSafetyTest extends AnyFunSuite with Matchers {
  import DerivedEnumSafetyTest.*

  test("a derived symbol cannot silently discard a case argument") {
    val schema = AvroSchema[Shape]
    val encoder = Encoder[Shape]
    val generic = encoder.encode(schema)
    generic(Shape.Point).toString shouldBe "Point"
    intercept[Avro4sEncodingException](generic(Shape.Disc(2)))
  }

  test("a default cannot discard enum case arguments either") {
    intercept[Avro4sEncodingException](AvroSchema[Drawing])
  }

  test("reject a case with arguments before committing its bytes to a binary stream") {
    val bytes = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Shape].to(bytes).build()
    try {
      intercept[Avro4sEncodingException](stream.write(Shape.Disc(2)))
      stream.write(Shape.Point)
    } finally stream.close()
    bytes.size() shouldBe 1
  }

  test("renamed and reordered symbols supply enum and field defaults in reader schemas") {
    val reader = new Schema.Parser().parse(AvroSchema[Message].toString)
    reader.getField("state").schema().getEnumDefault shouldBe "READY"
    reader.getField("state").defaultVal() shouldBe "READY"
    reader.getField("previous").defaultVal() shouldBe "READY"
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val in = AvroInputStream.binary[Message].from(Array[Byte](2)).build(writer, reader)
    try in.iterator.next() shouldBe Message(1) finally in.close()
  }
}
