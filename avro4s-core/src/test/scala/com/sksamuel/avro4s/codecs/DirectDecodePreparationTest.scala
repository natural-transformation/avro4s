package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.util.concurrent.atomic.AtomicInteger

object DirectDecodePreparationTest {
  case class Point(x: Int, y: Int)
  case class Labelled(label: Counted, point: Point)
  case class Counted(value: String)
  case class Numbers(values: List[Int])
}

/** Preparation reuse, and checks that must fail the same way on both paths. */
class DirectDecodePreparationTest extends AnyFunSuite with Matchers {
  import DirectDecodePreparationTest.*
  import DirectDecodeSupport.*

  private def bytesOf[T](encoder: Encoder[T], schema: Schema, values: T*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val enc = EncoderFactory.get().binaryEncoder(out, null)
    val writer = new GenericDatumWriter[Any](schema)
    values.foreach(v => writer.write(encoder.encode(schema)(v), enc))
    enc.flush()
    out.toByteArray
  }

  test("a record decoder keeps nothing: every call prepares a new direct reader") {
    val decoder = Decoder[Point]
    val schema = AvroSchema[Point]
    val first = decoder.directReader(schema)
    decoder.directReader(schema) should not be theSameInstanceAs(first)
  }

  test("every stream prepares a custom decoder inside a record once, as on the generic path") {
    val prepared = new AtomicInteger()
    given Encoder[Counted] = Encoder[String].contramap[Counted](_.value)
    given SchemaFor[Counted] = SchemaFor[String].forType[Counted]
    given Decoder[Counted] = new Decoder[Counted] {
      override def decode(schema: Schema): Any => Counted = {
        prepared.incrementAndGet()
        value => Counted(value.toString)
      }
    }
    val decoder = Decoder[Labelled]
    val schema = AvroSchema[Labelled]
    val bytes = bytesOf(Encoder[Labelled], schema, Labelled(Counted("a"), Point(1, 2)))
    for (_ <- 1 to 5)
      AvroInputStream.binary[Labelled](using decoder).from(bytes).build(schema, schema).iterator.toList shouldBe
        List(Labelled(Counted("a"), Point(1, 2)))
    // One preparation per stream: streams share nothing they prepared.
    prepared.get shouldBe 5
    // A PreparedDecoder wrapper (used by the Kafka serde) prepares once for its schema instance.
    val wrapper = new PreparedDecoder(decoder, schema)
    for (_ <- 1 to 5)
      AvroInputStream.binary[Labelled](using wrapper).from(bytes).build(schema, schema).iterator.toList shouldBe
        List(Labelled(Counted("a"), Point(1, 2)))
    prepared.get shouldBe 6
  }

  test("a decoder prepared before serialization still reads after it") {
    val decoder = Decoder[Point]
    val schema = AvroSchema[Point]
    decoder.directReader(schema)
    val buffer = new ByteArrayOutputStream()
    new ObjectOutputStream(buffer).writeObject(decoder)
    val copy = new ObjectInputStream(new ByteArrayInputStream(buffer.toByteArray)).readObject().asInstanceOf[Decoder[Point]]
    val bytes = bytesOf(Encoder[Point], schema, Point(3, 4))
    copy.directReader(schema).read(DecoderFactory.get().binaryDecoder(bytes, null)) shouldBe Point(3, 4)
  }

  test("an array count larger than the remaining bytes fails as on the generic path") {
    val schema = AvroSchema[Numbers]
    // A record with one array field: block count 1000 (zig-zag 2000), then only two ints.
    val bytes = Array[Byte](0xd0.toByte, 0x0f, 2, 4)
    val directOutcome = outcome(direct(Decoder[Numbers], schema, bytes))
    directOutcome shouldBe outcome(generic(Decoder[Numbers], schema, bytes))
    directOutcome.isLeft shouldBe true
  }

  test("the copied minimum element size matches Avro's zero-byte rule") {
    val nullRecord = SchemaBuilder.record("Z").fields().name("n").`type`().nullType().noDefault().endRecord()
    for (schema <- List(SchemaBuilder.builder().nullType(), SchemaBuilder.builder().intType(), nullRecord,
      SchemaBuilder.fixed("F0").size(0), SchemaBuilder.fixed("F3").size(3), AvroSchema[Point]))
      (com.sksamuel.avro4s.decoders.DirectArrays.minBytes(schema) == 0) shouldBe
        org.apache.avro.generic.GenericDatumReader.isZeroByteSchema(schema)
  }

  test("small and large byte array inputs read every value") {
    val schema = AvroSchema[Point]
    val bytes = bytesOf(Encoder[Point], schema, Point(1, 2), Point(3, 4))
    AvroInputStream.binary[Point].from(bytes).build(schema, schema).iterator.toList shouldBe List(Point(1, 2), Point(3, 4))
    val big = bytesOf(Encoder[Point], schema, (1 to 5000).map(i => Point(i, -i))*)
    AvroInputStream.binary[Point].from(big).build(schema, schema).iterator.size shouldBe 5000
  }
}
