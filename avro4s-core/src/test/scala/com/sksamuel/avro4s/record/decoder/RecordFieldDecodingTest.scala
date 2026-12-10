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
  case class Person(name: String, age: Int)
  case class Family(head: String, child: Option[Person])
  case class Optional(a: String, b: Option[String])

  case class Event(@AvroAlias("oldTime") time: Instant)
  case class OptionalEvent(@AvroAlias("oldTime") time: Option[Instant])
  case class Events(@AvroAlias("oldTimes") times: List[Instant])
  case class Price(@AvroAlias("oldAmount") amount: BigDecimal)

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
    ids.distinct shouldBe ids
    // Magnolia runs a default once more, before its first use, to find out whether there is one.
    defaults.get - before should be <= 4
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

  test("the unit of the elements of a list") {
    val decode = Decoder[Events].decode(recordOf("times", Schema.createArray(millis)))
    decode(record(recordOf("oldTimes", Schema.createArray(micros)), "oldTimes" -> java.util.List.of(1000000L))) shouldBe Events(List(second))
  }

  test("the scale of a decimal") {
    val decode = Decoder[Price].decode(recordOf("amount", decimal(2)))
    decode(record(recordOf("oldAmount", decimal(4)), "oldAmount" -> decimalBytes("1.2345", decimal(4)))) shouldBe Price(BigDecimal("1.2345"))
    decode(record(recordOf("oldAmount", decimal(2)), "oldAmount" -> decimalBytes("1.23", decimal(2)))) shouldBe Price(BigDecimal("1.23"))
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
