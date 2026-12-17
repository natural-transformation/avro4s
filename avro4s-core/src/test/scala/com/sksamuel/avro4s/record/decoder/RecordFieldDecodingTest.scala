package com.sksamuel.avro4s.record.decoder

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.OptionDecoder
import org.apache.avro.{Conversions, LogicalTypes, Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericRecord}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

object RecordFieldDecodingTest {
  val defaults = new AtomicInteger

  case class Counted(name: String, id: Int = RecordFieldDecodingTest.defaults.incrementAndGet())
  case class NoDefault(name: String, id: Int = sys.error("the default failed"))

  // A default that works only once.
  val ids: Iterator[Int] = Iterator.single(42)
  case class Once(name: String, id: Int = RecordFieldDecodingTest.ids.next())
  case class Person(name: String, age: Int)
  case class Family(head: String, child: Option[Person])
  case class Optional(a: String, b: Option[String])
  case class Required(a: String, b: Instant)

  case class Event(@AvroAlias("oldTime") time: Instant)
  case class Envelope(event: Event = Event(Instant.EPOCH))
  case class OptionalEvent(@AvroAlias("oldTime") time: Option[Instant])
  case class Events(@AvroAlias("oldTimes") times: List[Instant])
  case class OptionalEvents(@AvroAlias("oldTimes") times: List[Option[Instant]])
  case class EventsByName(@AvroAlias("oldTimes") times: Map[String, Option[Instant]])
  case class Price(@AvroAlias("oldAmount") amount: BigDecimal)
  case class PriceOrZero(@AvroAlias("oldAmount") amount: BigDecimal = 0)
  case class Prices(@AvroAlias("oldAmounts") amounts: List[Option[BigDecimal]])

  sealed trait Size
  case object Small extends Size
  case object Large extends Size
  case class Shirt(size: Size)
}

/** How a record decoder finds the value of each field, when a record's schema is not the prepared one. */
class RecordFieldDecodingTest extends AnyFunSuite with Matchers {
  import RecordFieldDecodingTest.*

  private def record(schema: Schema, values: (String, Any)*): GenericRecord = {
    val record = new GenericData.Record(schema)
    values.foreach((name, value) => record.put(name, value))
    record
  }

  private def recordOf(field: String, schema: Schema): Schema =
    SchemaBuilder.record("Written").fields().name(field).`type`(schema).noDefault().endRecord()

  private val nameOnly = SchemaBuilder.record("Written").fields().requiredString("name").endRecord()
  private val nameAndId = SchemaBuilder.record("Written").fields().requiredString("name").requiredInt("id").endRecord()
  private val nameAndAge = SchemaBuilder.record("Person").fields().requiredString("name").requiredInt("age").endRecord()

  private val long = Schema.create(Schema.Type.LONG)
  private val millis = LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG))
  private val micros = LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG))
  private def nullable(schema: Schema) = Schema.createUnion(Schema.create(Schema.Type.NULL), schema)
  private def decimal(scale: Int) = LogicalTypes.decimal(8, scale).addToSchema(Schema.create(Schema.Type.BYTES))
  private def decimalBytes(value: String, schema: Schema) =
    new Conversions.DecimalConversion().toBytes(new java.math.BigDecimal(value), schema, schema.getLogicalType)

  // ---- Scala defaults ----

  test("a field that is present never runs its scala default") {
    val before = defaults.get
    val decode = Decoder[Counted].decode(nameAndId)
    decode(record(nameAndId, "name" -> "a", "id" -> 77)) shouldBe Counted("a", 77)
    val other = SchemaBuilder.record("Other").fields().requiredInt("id").requiredString("name").endRecord()
    decode(record(other, "name" -> "b", "id" -> 78)) shouldBe Counted("b", 78)
    defaults.get shouldBe before
  }

  test("preparing a decoder for a schema without the field does not run its scala default") {
    val before = defaults.get
    Decoder[Counted].decode(nameOnly)
    defaults.get shouldBe before
  }

  test("a scala default runs for each record that lacks the field") {
    val decode = Decoder[Counted].decode(nameAndId)
    val before = defaults.get
    val ids = List.fill(3)(decode(record(nameOnly, "name" -> "a")).id)
    ids shouldBe List(before + 1, before + 2, before + 3)
    defaults.get shouldBe before + 3
  }

  test("a scala default runs once for a record that lacks the field") {
    Decoder[Once].decode(nameAndId)(record(nameOnly, "name" -> "a")) shouldBe Once("a", 42)
  }

  test("a scala default runs once for a value that cannot be decoded") {
    val textId = SchemaBuilder.record("Written").fields().requiredString("name").requiredString("id").endRecord()
    val decode = Decoder[Counted].decode(nameAndId)
    val before = defaults.get
    decode(record(textId, "name" -> "a", "id" -> "not a number")) shouldBe Counted("a", before + 1)
    defaults.get shouldBe before + 1
  }

  test("a scala default that fails only matters to a record that lacks the field") {
    val decode = Decoder[NoDefault].decode(nameAndId)
    decode(record(nameAndId, "name" -> "a", "id" -> 5)) shouldBe NoDefault("a", 5)
    intercept[RuntimeException](decode(record(nameOnly, "name" -> "a"))).getMessage shouldBe "the default failed"
    decode(record(nameAndId, "name" -> "a", "id" -> 6)) shouldBe NoDefault("a", 6)
  }

  // ---- required fields ----

  test("a decoder prepared with a schema that lacks a required field reads it from a record that has it") {
    val decode = Decoder[Person].decode(nameOnly)
    decode(record(nameAndAge, "name" -> "ann", "age" -> 42)) shouldBe Person("ann", 42)
    val error = intercept[Avro4sDecodingException](decode(record(nameOnly, "name" -> "bob")))
    error.getMessage should include("\"age\"")
    decode(record(nameAndAge, "name" -> "cy", "age" -> 43)) shouldBe Person("cy", 43)
  }

  test("a nested record that lacks a required field matters only when there is one") {
    val person = SchemaBuilder.record("Person").fields().requiredString("name").endRecord()
    val family = SchemaBuilder.record("Family").fields().requiredString("head").name("child").`type`(nullable(person)).noDefault().endRecord()
    val decode = Decoder[Family].decode(family)
    decode(record(family, "head" -> "ann", "child" -> null)) shouldBe Family("ann", None)
    intercept[Avro4sDecodingException](decode(record(family, "head" -> "ann", "child" -> record(person, "name" -> "bob"))))
      .getMessage should include("\"age\"")
  }

  // ---- optional fields ----

  private val onlyA = SchemaBuilder.record("Written").fields().requiredString("a").endRecord()

  test("an absent optional field is None, also with a decoder made from the standard one") {
    val standard = new OptionDecoder[String](summon[Decoder[String]])
    given Decoder[Option[String]] = standard.map(identity).map(_.map(_.trim))
    Decoder[Optional].decode(onlyA)(record(onlyA, "a" -> new Utf8("x"))) shouldBe Optional("x", None)
  }

  test("an absent optional field goes through the functions of its decoder") {
    val standard = new OptionDecoder[String](summon[Decoder[String]])
    given Decoder[Option[String]] = standard.map(_.orElse(Some("none")))
    Decoder[Optional].decode(onlyA)(record(onlyA, "a" -> new Utf8("x"))) shouldBe Optional("x", Some("none"))
  }

  test("a decoder prepared with a schema that lacks an optional field reads it from a record that requires it") {
    val both = SchemaBuilder.record("Written").fields().requiredString("a").requiredString("b").endRecord()
    val optionalB = SchemaBuilder.record("Written").fields().requiredString("a").optionalString("b").endRecord()
    val decode = Decoder[Optional].decode(onlyA)
    for (_ <- 1 to 2) {
      decode(record(onlyA, "a" -> "x")) shouldBe Optional("x", None)
      decode(record(both, "a" -> "x", "b" -> "bar")) shouldBe Optional("x", Some("bar"))
      decode(record(optionalB, "a" -> "x", "b" -> "bar")) shouldBe Optional("x", Some("bar"))
      decode(record(optionalB, "a" -> "x", "b" -> null)) shouldBe Optional("x", None)
    }
  }

  test("a decoder prepared with a schema that requires an optional field") {
    val required = SchemaBuilder.record("Written").fields().requiredString("a").requiredString("b").endRecord()
    val decode = Decoder[Optional].decode(required)
    decode(record(required, "a" -> "x", "b" -> "bar")) shouldBe Optional("x", Some("bar"))
    decode(record(onlyA, "a" -> "x")) shouldBe Optional("x", None)
    // A record in another unit, and one where the field is optional.
    val decodeEvent = Decoder[OptionalEvent].decode(recordOf("time", millis))
    decodeEvent(record(recordOf("time", micros), "time" -> 1000000L)) shouldBe OptionalEvent(Some(second))
    decodeEvent(record(recordOf("time", nullable(micros)), "time" -> 1000000L)) shouldBe OptionalEvent(Some(second))
    decodeEvent(record(recordOf("time", nullable(micros)), "time" -> null)) shouldBe OptionalEvent(None)
  }

  test("an optional field that can only be null") {
    val schema = SchemaBuilder.record("Written").fields().requiredString("a").name("b").`type`().nullType().noDefault().endRecord()
    for (prepared <- Seq(schema, onlyA))
      Decoder[Optional].decode(prepared)(record(schema, "a" -> "x", "b" -> null)) shouldBe Optional("x", None)
  }

  test("a decoder prepared with a schema that lacks a required field reads it from a record where it is optional") {
    val schema = SchemaBuilder.record("Written").fields().requiredString("a")
      .name("b").`type`(nullable(millis)).noDefault().endRecord()
    Decoder[Required].decode(onlyA)(record(schema, "a" -> "x", "b" -> 1000L)) shouldBe Required("x", second)
  }

  // ---- units ----

  private val second = Instant.ofEpochSecond(1)

  test("a field is decoded with the unit its record was written in, whatever the unit of the prepared schema") {
    val decode = Decoder[Event].decode(recordOf("time", millis))
    val inMicros = recordOf("oldTime", micros)
    val inMillis = recordOf("oldTime", millis)
    val sameName = recordOf("time", micros)
    for (_ <- 1 to 3) {
      decode(record(inMicros, "oldTime" -> 1000000L)) shouldBe Event(second)
      decode(record(inMillis, "oldTime" -> 1000L)) shouldBe Event(second)
      decode(record(sameName, "time" -> 1000000L)) shouldBe Event(second)
      decode(record(recordOf("time", millis), "time" -> 1000L)) shouldBe Event(second)
    }
  }

  test("a field without a unit is decoded with the unit of the prepared schema") {
    val decode = Decoder[Event].decode(recordOf("time", millis))
    decode(record(recordOf("oldTime", long), "oldTime" -> 1000L)) shouldBe Event(second)
  }

  test("a local timestamp has the unit of the other timestamp") {
    val local = LogicalTypes.localTimestampMillis().addToSchema(Schema.create(Schema.Type.LONG))
    val decode = Decoder[Event].decode(recordOf("time", millis))
    decode(record(recordOf("oldTime", local), "oldTime" -> 1000L)) shouldBe Event(second)
  }

  test("a field with a unit the decoder does not know fails instead of reading a wrong value") {
    val timeOfDay = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val decode = Decoder[Event].decode(recordOf("time", millis))
    intercept[Avro4sConfigurationException](decode(record(recordOf("oldTime", timeOfDay), "oldTime" -> 1000L)))
  }

  test("the unit of an optional field") {
    val decode = Decoder[OptionalEvent].decode(recordOf("time", nullable(millis)))
    val optional = recordOf("oldTime", nullable(micros))
    decode(record(optional, "oldTime" -> 1000000L)) shouldBe OptionalEvent(Some(second))
    decode(record(optional, "oldTime" -> null)) shouldBe OptionalEvent(None)
    // The field was required when this record was written.
    decode(record(recordOf("oldTime", micros), "oldTime" -> 1000000L)) shouldBe OptionalEvent(Some(second))
    decode(record(recordOf("oldTime", millis), "oldTime" -> 1000L)) shouldBe OptionalEvent(Some(second))
  }

  test("the unit of a field that was optional when the record was written") {
    val decode = Decoder[Event].decode(recordOf("time", millis))
    decode(record(recordOf("oldTime", nullable(micros)), "oldTime" -> 1000000L)) shouldBe Event(second)
  }

  test("a required timestamp keeps the selected writer unit when the reader schema allows null") {
    val read = FromRecord[Event](recordOf("time", nullable(millis)))
    val nil = Schema.create(Schema.Type.NULL)
    for (field <- Seq(micros, nullable(micros), Schema.createUnion(nil, AvroSchema[Int], micros))) {
      read.from(record(recordOf("time", field), "time" -> 1000001L)) shouldBe Event(second.plusNanos(1000L))
    }
    val sameUnit = Schema.createUnion(nil, AvroSchema[String], millis)
    read.from(record(recordOf("time", sameUnit), "time" -> 1000L)) shouldBe Event(second)
  }

  test("a present event is not replaced by its enclosing default when the reader allows a nullable timestamp") {
    def envelope(event: Schema) = SchemaBuilder.record("Envelope").fields().name("event").`type`(event).noDefault().endRecord()
    val decode = Decoder[Envelope].decode(envelope(recordOf("time", nullable(millis))))
    val written = recordOf("oldTime", nullable(micros))
    val event = record(written, "oldTime" -> 1000000L)
    decode(record(envelope(written), "event" -> event)) shouldBe Envelope(Event(second))
  }

  test("a changed writer never repeats a rejected reader preparation") {
    var attempts = 0
    given Decoder[Instant] = new Decoder[Instant] {
      def decode(schema: Schema): Any => Instant = {
        if (schema.isUnion) attempts += 1
        Decoder.InstantDecoder.decode(schema)
      }
    }
    val read = Decoder[Event].decode(recordOf("time", nullable(millis)))
    for (writer <- Seq(micros, nullable(micros), micros)) {
      read(record(recordOf("oldTime", writer), "oldTime" -> 1000000L)) shouldBe Event(second)
    }
    attempts shouldBe 1
  }

  test("the unit of the elements of a list") {
    val written = record(recordOf("oldTimes", Schema.createArray(micros)), "oldTimes" -> java.util.List.of(1000000L))
    val array = Schema.createArray(millis)
    for (field <- Seq(array, nullable(array), Schema.createArray(nullable(millis)))) {
      Decoder[Events].strict.decode(recordOf("times", field))(written) shouldBe Events(List(second))
    }
  }

  test("the unit of elements that are optional now and were required when the record was written") {
    val decode = Decoder[OptionalEvents].decode(recordOf("times", Schema.createArray(nullable(millis))))
    val written = recordOf("oldTimes", Schema.createArray(micros))
    decode(record(written, "oldTimes" -> java.util.List.of(1000000L))) shouldBe OptionalEvents(List(Some(second)))
    val optional = recordOf("oldTimes", nullable(Schema.createArray(nullable(micros))))
    decode(record(optional, "oldTimes" -> java.util.Arrays.asList(1000000L, null))) shouldBe OptionalEvents(List(Some(second), None))
  }

  test("the unit of map values that are optional now and were required when the record was written") {
    val map = Schema.createMap(nullable(millis))
    val written = recordOf("oldTimes", Schema.createMap(micros))
    for (field <- Seq(map, nullable(map))) {
      val decode = Decoder[EventsByName].decode(recordOf("times", field))
      decode(record(written, "oldTimes" -> java.util.Map.of("a", 1000000L))) shouldBe EventsByName(Map("a" -> Some(second)))
    }
  }

  test("the unit of elements that are required now and were optional when the record was written") {
    val decode = Decoder[Events].decode(recordOf("times", Schema.createArray(millis)))
    val written = recordOf("oldTimes", Schema.createArray(nullable(micros)))
    decode(record(written, "oldTimes" -> java.util.List.of(1000000L))) shouldBe Events(List(second))
  }

  test("a decimal is decoded from the type its record was written in") {
    val unscaled = java.nio.ByteBuffer.allocate(4).putInt(1234).array()
    val fixed = LogicalTypes.decimal(8, 2).addToSchema(SchemaBuilder.fixed("Amount").size(4))
    val text = Schema.create(Schema.Type.STRING)
    // Every way to write 12.34. A failed decimal would be read as its default.
    val written = Seq(fixed -> new GenericData.Fixed(fixed, unscaled), decimal(2) -> decimalBytes("12.34", decimal(2)), text -> new Utf8("12.34"))
    for ((storage, _) <- written; prepared <- Seq(storage, nullable(storage)); (schema, value) <- written)
      withClue(s"prepared with $prepared, written as $schema: ") {
        Decoder[PriceOrZero].decode(recordOf("amount", prepared))(record(recordOf("oldAmount", schema), "oldAmount" -> value)) shouldBe
          PriceOrZero(BigDecimal("12.34"))
      }
    val decode = Decoder[Prices].decode(recordOf("amounts", Schema.createArray(nullable(decimal(2)))))
    decode(record(recordOf("oldAmounts", Schema.createArray(fixed)), "oldAmounts" -> java.util.List.of(new GenericData.Fixed(fixed, unscaled)))) shouldBe
      Prices(List(Some(BigDecimal("12.34"))))
  }

  test("a value of another type that the decoder takes anyway") {
    // Written as an Int, with no unit. The decoder cannot be prepared for that, and need not be.
    val decode = Decoder[Event].decode(recordOf("time", millis))
    decode(record(recordOf("oldTime", Schema.create(Schema.Type.INT)), "oldTime" -> 1000)) shouldBe Event(second)
  }

  test("the scale of a decimal") {
    val cents = decimal(2)
    val fine = decimal(4)
    for (field <- Seq(cents, nullable(cents))) {
      val decode = Decoder[Price].decode(recordOf("amount", field))
      for (written <- Seq(fine, nullable(fine))) {
        decode(record(recordOf("oldAmount", written), "oldAmount" -> decimalBytes("1.2345", fine))) shouldBe Price(BigDecimal("1.2345"))
      }
      decode(record(recordOf("oldAmount", cents), "oldAmount" -> decimalBytes("1.23", cents))) shouldBe Price(BigDecimal("1.23"))
    }
  }

  test("an enum is decoded by the name of its symbol, whatever their order in the record's schema") {
    val decode = Decoder[Shirt].decode(recordOf("size", AvroSchema[Size]))
    for (symbols <- Seq(Seq("Small", "Large"), Seq("Large", "Small"))) {
      val schema = SchemaBuilder.enumeration("Size").symbols(symbols*)
      def shirt(symbol: String) = decode(record(recordOf("size", schema), "size" -> new GenericData.EnumSymbol(schema, symbol)))
      shirt("Small") shouldBe Shirt(Small)
      shirt("Large") shouldBe Shirt(Large)
    }
  }
}
