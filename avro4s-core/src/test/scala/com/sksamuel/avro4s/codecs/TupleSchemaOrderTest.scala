package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.encoders.Tuple2Encoder
import org.apache.avro.Schema
import org.apache.avro.generic.GenericRecord
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.LocalDate
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using

class TupleSchemaOrderTest extends AnyFunSuite with Matchers {
  private def checkOrders[T: SchemaFor: Encoder: Decoder](value: T): Unit = {
    val original = AvroSchema[T]
    for (fields <- original.getFields.asScala.toList.permutations) {
      val schema = Schema.createRecord(original.getName, null, original.getNamespace, false)
      schema.setFields(fields.map(field => new Schema.Field(field.name(), field.schema())).asJava)
      Decoder[T].decode(schema)(Encoder[T].encode(schema)(value)) shouldBe value
      for (format <- List(AvroFormat.Binary, AvroFormat.Json, AvroFormat.Data)) {
        val bytes = new ByteArrayOutputStream()
        val output = (format match {
          case AvroFormat.Binary => AvroOutputStream.binary(schema, Encoder[T])
          case AvroFormat.Json => AvroOutputStream.json(schema, Encoder[T])
          case AvroFormat.Data => AvroOutputStream.data(schema, Encoder[T])
        }).to(bytes).build()
        try output.write(value) finally output.close()
        val input = (format match {
          case AvroFormat.Binary => AvroInputStream.binary[T]
          case AvroFormat.Json => AvroInputStream.json[T]
          case AvroFormat.Data => AvroInputStream.data[T]
        }).from(bytes.toByteArray).build(schema, schema)
        try input.iterator.toList shouldBe List(value) finally input.close()
      }
    }
  }

  test("tuple arities two through five keep named element schemas in every field order") {
    val date = LocalDate.of(2026, 12, 12)
    val bytes = ByteBuffer.wrap(Array[Byte](1, 2))
    val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
    checkOrders(("text", date))
    checkOrders(("text", date, true))
    checkOrders(("text", date, true, bytes))
    checkOrders(("text", date, true, bytes, uuid))
  }

  test("5.3.0 decimal tuples keep ordered bytes and previously lost precision cannot be recovered") {
    type Pair = (BigDecimal, BigDecimal)
    def fixture(name: String) = getClass.getResourceAsStream(s"/tuple-decimals/5.3.0/$name")
    val original = (BigDecimal("1.23"), BigDecimal("4.5678"))
    val corrupted = (BigDecimal("123.00"), BigDecimal("0.0457"))
    val encoder = Encoder[Pair]
    val decoder = Decoder[Pair]
    for (layout <- List("ordered", "reordered")) {
      val schema = Using.resource(fixture(s"$layout.avsc"))(in => new Schema.Parser().parse(in))
      val old = Using.resource(fixture(s"$layout.bin"))(_.readAllBytes())
      val expected = if (layout == "ordered") original else corrupted
      DirectDecodeSupport.direct(decoder, schema, old) shouldBe expected
      val current = DirectEncodeFixtures.directBytes(encoder, schema, original)
      if (layout == "ordered") current shouldBe old
      DirectDecodeSupport.direct(decoder, schema, current) shouldBe original
    }
  }

  test("an unused optional tuple retains preparation behavior when named fields are missing") {
    val missing = Schema.createRecord("Missing", null, "tuples", false)
    missing.setFields(List(
      new Schema.Field("a", Schema.create(Schema.Type.INT)),
      new Schema.Field("b", Schema.create(Schema.Type.INT))).asJava)
    val schema = Schema.createUnion(Schema.create(Schema.Type.NULL), missing)
    val encoder = Encoder[Option[(Int, Int)]]
    encoder.encode(schema)(None) shouldBe null
    val bytes = new ByteArrayOutputStream()
    val output = AvroOutputStream.binary(schema, encoder).to(bytes).build()
    output.write(None)
    intercept[org.apache.avro.AvroRuntimeException](output.write(Some((1, 2))))
    output.write(None)
    output.close()
    bytes.toByteArray.toSeq shouldBe Seq[Byte](0, 0)
  }

  test("equal Scala element types still use their own byte and string schemas") {
    val schema = Schema.createRecord("TextPair", null, "tuples", false)
    schema.setFields(List(
      new Schema.Field("_2", Schema.create(Schema.Type.STRING)),
      new Schema.Field("_1", Schema.create(Schema.Type.BYTES))).asJava)
    val encoded = Encoder[(String, String)].encode(schema)(("bytes", "text")).asInstanceOf[GenericRecord]
    encoded.get("_1") shouldBe ByteBuffer.wrap("bytes".getBytes("UTF-8"))
    encoded.get("_2") shouldBe new Utf8("text")
  }

  test("custom element codecs prepare and encode in tuple order even when wire fields are reversed") {
    val first = Schema.create(Schema.Type.STRING)
    val second = Schema.create(Schema.Type.STRING)
    val schema = Schema.createRecord("ObservedPair", null, "tuples", false)
    schema.setFields(List(new Schema.Field("_2", second), new Schema.Field("_1", first)).asJava)
    var calls = List.empty[String]
    def element(name: String, expected: Schema): Encoder[String] = new Encoder[String] {
      def encode(actual: Schema): String => AnyRef = {
        actual should be theSameInstanceAs expected
        calls = calls :+ s"prepare $name"
        value => { calls = calls :+ s"encode $name"; new Utf8(value) }
      }
    }
    val encoder = new Tuple2Encoder(element("_1", first), element("_2", second))
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary(schema, encoder).to(out).build()
    stream.write(("one", "two"))
    stream.close()
    calls shouldBe List("prepare _1", "prepare _2", "encode _1", "encode _2")
    val input = AvroInputStream.binary[(String, String)].from(out.toByteArray).build(schema, schema)
    try input.iterator.next() shouldBe (("one", "two")) finally input.close()
  }
}
