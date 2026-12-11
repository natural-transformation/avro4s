package com.sksamuel.avro4s.kafka

import com.sksamuel.avro4s.{AvroFormat, AvroOutputStream, Decoder, Encoder, SchemaFor}
import org.apache.avro.Schema
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.EOFException
import java.util.concurrent.atomic.AtomicInteger

case class SerdeEvent(name: String, count: Long)

object GenericSerdeSchemaTest {
  val encoder: Encoder[SerdeEvent] = Encoder[SerdeEvent]
  val decoder: Decoder[SerdeEvent] = Decoder[SerdeEvent]

  /** The derived schema, and the same record with its two fields swapped. */
  val nameFirst: Schema = SchemaFor[SerdeEvent].schema
  val countFirst: Schema = {
    val fields = java.util.List.of(nameFirst.getField("count"), nameFirst.getField("name"))
      .stream().map(field => new Schema.Field(field, field.schema())).toList
    Schema.createRecord(nameFirst.getName, null, nameFirst.getNamespace, false, fields)
  }

  // SerdeEvent("x", 1) in the two layouts. Avro writes a length of one and the number one as 02.
  val event: SerdeEvent = SerdeEvent("x", 1)
  val nameFirstBytes: Array[Byte] = Array(2, 'x', 2)
  val countFirstBytes: Array[Byte] = Array(2, 2, 'x')

  /** Counts its preparations, and delegates them. */
  final class CountingEncoder extends Encoder[SerdeEvent] {
    val preparations = new AtomicInteger()
    def encode(schema: Schema): SerdeEvent => AnyRef = { preparations.incrementAndGet(); encoder.encode(schema) }
  }

  /** A serde that replaces the public `schema` member. */
  final class OverridingSerde(format: AvroFormat, encoder: Encoder[SerdeEvent])
    extends GenericSerde[SerdeEvent](format)(using SchemaFor.from[SerdeEvent](nameFirst), encoder, decoder) {
    override val schema: Schema = countFirst
  }
}

/** Which schema a serde writes and reads with, and messages that cannot be written or read. */
class GenericSerdeSchemaTest extends AnyFlatSpec with Matchers {
  import GenericSerdeSchemaTest.*

  "a subclass that overrides schema" should "write with the schema of SchemaFor and read with its own" in {
    val serde = new OverridingSerde(AvroFormat.Binary, encoder)
    serde.serialize("t", event) shouldBe nameFirstBytes
    serde.deserialize("t", countFirstBytes) shouldBe event
    val json = new OverridingSerde(AvroFormat.Json, encoder).serialize("t", event)
    new String(json, "UTF-8") shouldBe """{"name":"x","count":1}"""
    val data = new OverridingSerde(AvroFormat.Data, encoder).serialize("t", event)
    new String(data, "ISO-8859-1") should include(nameFirst.toString)
  }

  it should "prepare its encoder once for many messages" in {
    val counting = new CountingEncoder
    val serde = new OverridingSerde(AvroFormat.Binary, counting)
    for (_ <- 1 to 5) serde.serialize("t", event)
    counting.preparations.get() shouldBe 1
  }

  "a serde" should "keep the schema that SchemaFor had when the serde was built" in {
    var current = nameFirst
    val changing: SchemaFor[SerdeEvent] = SchemaFor.from[SerdeEvent](current)
    val serde = new GenericSerde[SerdeEvent]()(using changing, encoder, decoder)
    serde.serialize("t", event) shouldBe nameFirstBytes
    current = countFirst
    serde.serialize("t", event) shouldBe nameFirstBytes
    new GenericSerde[SerdeEvent]()(using changing, encoder, decoder).serialize("t", event) shouldBe countFirstBytes
  }

  it should "stay usable after a message that cannot be written" in {
    val refusing = encoder.contramap[SerdeEvent] { e => if (e.count < 0) throw new IllegalArgumentException("negative") else e }
    for (format <- List(AvroFormat.Binary, AvroFormat.Json, AvroFormat.Data)) {
      val serde = new GenericSerde[SerdeEvent](format)(using SchemaFor[SerdeEvent], refusing, decoder)
      for (_ <- 1 to 3) {
        intercept[IllegalArgumentException](serde.serialize("t", SerdeEvent("bad" * 1000, -1))).getMessage shouldBe "negative"
        serde.deserialize("t", serde.serialize("t", event)) shouldBe event
      }
    }
  }

  it should "report a message that Avro's generic writer refuses as before, and stay usable" in {
    // A custom encoder has no direct writer: Avro's generic writer writes its value.
    val custom = new Encoder[SerdeEvent] {
      def encode(schema: Schema): SerdeEvent => AnyRef = {
        val encode = encoder.encode(schema)
        e => if (e.count < 0) Integer.valueOf(1) else encode(e)
      }
    }
    val bad = SerdeEvent("bad", -1)
    val serde = new GenericSerde[SerdeEvent]()(using SchemaFor[SerdeEvent], custom, decoder)
    val stream = AvroOutputStream.binary[SerdeEvent](nameFirst, custom).to(new java.io.ByteArrayOutputStream()).build()
    val expected = intercept[Exception](stream.write(bad))
    val error = intercept[Exception](serde.serialize("t", bad))
    error.getClass shouldBe expected.getClass
    error.getMessage shouldBe expected.getMessage
    serde.serialize("t", event) shouldBe nameFirstBytes
  }

  it should "return a new array for every message" in {
    val serde = new GenericSerde[SerdeEvent]()(using SchemaFor[SerdeEvent], encoder, decoder)
    val first = serde.serialize("t", event)
    java.util.Arrays.fill(first, 0.toByte)
    serde.serialize("t", event) shouldBe nameFirstBytes
  }

  it should "fail with EOFException for a message that ends inside its last number" in {
    // Pins a difference to an input stream, which reports an invalid number for some such cuts.
    val serde = new GenericSerde[SerdeEvent]()(using SchemaFor[SerdeEvent], encoder, decoder)
    val message = serde.serialize("t", SerdeEvent("名前名前", 300))
    intercept[EOFException](serde.deserialize("t", message.dropRight(1)))
    serde.deserialize("t", message) shouldBe SerdeEvent("名前名前", 300)
  }
}
