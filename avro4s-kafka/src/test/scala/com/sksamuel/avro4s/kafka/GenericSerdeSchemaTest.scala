package com.sksamuel.avro4s.kafka

import com.sksamuel.avro4s.{AvroFormat, AvroName, AvroOutputStream, Decoder, Encoder, SchemaFor}
import org.apache.avro.{AvroTypeException, Schema, SchemaBuilder}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.EOFException
import java.util.concurrent.atomic.AtomicInteger

case class SerdeEvent(name: String, count: Long)

object GenericSerdeSchemaTest {
  @AvroName("Message")
  final case class OldMessage(id: Int, amount: Option[Int] = None, tail: Int)
  final case class Message(id: Int, amount: Option[Int] = Some(1), tail: Int)

  sealed trait Action
  final case class Created(id: String, amount: Long) extends Action
  sealed trait Only
  final case class Empty() extends Only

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

  it should "use the known writer's union tags after an optional default changes" in {
    val serde = new GenericSerde[Message]()
    val old = SchemaFor[OldMessage].schema
    old.getField("amount").schema().getIndexNamed("null") shouldBe 0
    serde.schema.getField("amount").schema().getIndexNamed("null") shouldBe 1

    // Independent wire examples. The last int must still be 7 after consuming either branch.
    val historical = serde.deserializerFor(old)
    for (reader <- List(historical, GenericSerdeStreamsTest.roundTrip(historical))) {
      reader.deserialize("t", Array[Byte](2, 2, 100, 14)) shouldBe Message(1, Some(50), 7)
      reader.deserialize("t", Array[Byte](2, 0, 14)) shouldBe Message(1, None, 7)
      reader.deserialize("t", null) shouldBe null
    }

    val current = Message(1, Some(50), 7)
    val bytes = serde.serialize("t", current)
    bytes shouldBe Array[Byte](2, 0, 100, 14)
    serde.deserialize("t", bytes) shouldBe current
  }

  // Version 5.1.0 derived a one-branch union for a sealed trait with one record subtype. These are its
  // bytes, as in the fixtures of avro4s-core. There was no Kafka module of 5.1.0 to write them.
  private val created: Action = Created("a", 7L)
  private val oldBytes = Array[Byte](0, 2, 'a', 14)
  private val newBytes = Array[Byte](2, 'a', 14)

  it should "read the one-branch union of 5.1.0 with the writer schema, and misread it without" in {
    val serde = new GenericSerde[Action]()
    val old = Schema.createUnion(serde.schema)
    serde.serialize("t", created) shouldBe newBytes
    serde.deserialize("t", newBytes) shouldBe created
    serde.deserialize("t", oldBytes) shouldBe Created("", 1L)

    val historical = serde.deserializerFor(old)
    for (reader <- List(historical, GenericSerdeStreamsTest.roundTrip(historical))) {
      reader.deserialize("t", oldBytes) shouldBe created
      reader.deserialize("t", null) shouldBe null
    }
    // After first use as well.
    GenericSerdeStreamsTest.roundTrip(historical).deserialize("t", oldBytes) shouldBe created
    serde.serialize("t", null) shouldBe null
  }

  it should "read the JSON union wrapper of 5.1.0 and keep writing the bare record" in {
    val serde = new GenericSerde[Action](AvroFormat.Json)
    val old = Schema.createUnion(serde.schema)
    val input = s"""{"${serde.schema.getFullName}":{"id":"a","amount":7}}""".getBytes("UTF-8")
    val historical = serde.deserializerFor(old)
    historical.deserialize("t", input) shouldBe created
    historical.deserialize("t", null) shouldBe null
    new String(serde.serialize("t", created), "UTF-8") shouldBe """{"id":"a","amount":7}"""
  }

  it should "write the one-branch union of 5.1.0 when its schema is supplied" in {
    val bare = SchemaFor.derived[Action].schema
    given SchemaFor[Action] = SchemaFor[Action](Schema.createUnion(bare))
    val serde = new GenericSerde[Action]()
    def check(serde: GenericSerde[Action]): Unit = {
      serde.serialize("t", created) shouldBe oldBytes
      serde.deserialize("t", oldBytes) shouldBe created
      serde.deserializerFor(bare).deserialize("t", newBytes) shouldBe created
      serde.deserialize("t", null) shouldBe null
      intercept[AvroTypeException](serde.deserialize("t", newBytes))
    }
    check(GenericSerdeStreamsTest.roundTrip(serde))
    check(serde)
    // The prepared codecs are not part of the serialized serde.
    check(GenericSerdeStreamsTest.roundTrip(serde))
    for (format <- List(AvroFormat.Json, AvroFormat.Data)) {
      val other = new GenericSerde[Action](format)
      other.deserialize("t", other.serialize("t", created)) shouldBe created
    }
  }

  it should "only notice a wrong index of a record without fields with the writer schema" in {
    val serde = new GenericSerde[Only]()
    serde.serialize("t", Empty()) shouldBe empty
    // The bare record has no bytes, so the serde looks at none of these.
    for (message <- List(Array.emptyByteArray, Array[Byte](0), Array[Byte](1))) serde.deserialize("t", message) shouldBe Empty()
    serde.deserialize("t", null) shouldBe null

    val historical = serde.deserializerFor(Schema.createUnion(serde.schema))
    historical.deserialize("t", Array[Byte](0)) shouldBe Empty()
    historical.deserialize("t", null) shouldBe null
    intercept[EOFException](historical.deserialize("t", Array.emptyByteArray))
    for (index <- List[Byte](1, 2)) intercept[AvroTypeException](historical.deserialize("t", Array(index)))
  }

  it should "resolve JSON with a supplied writer schema and prefer the header of a data file" in {
    val json = new GenericSerde[Message](AvroFormat.Json)
    val old = SchemaBuilder.record(json.schema.getFullName).fields().requiredInt("id").requiredInt("tail").endRecord()
    val input = """{"id":1,"tail":7}""".getBytes("UTF-8")
    json.deserializerFor(old).deserialize("t", input) shouldBe Message(1, Some(1), 7)

    val data = new GenericSerde[SerdeEvent](AvroFormat.Data)
    val wrong = Schema.create(Schema.Type.STRING)
    data.deserializerFor(wrong).deserialize("t", data.serialize("t", event)) shouldBe event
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
