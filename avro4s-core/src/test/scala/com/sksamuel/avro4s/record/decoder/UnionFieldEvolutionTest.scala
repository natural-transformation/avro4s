package com.sksamuel.avro4s.record.decoder

import com.sksamuel.avro4s.*
import org.apache.avro.generic.GenericData
import org.apache.avro.{Conversions, LogicalTypes, Schema}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer
import java.time.{Instant, LocalDate, LocalTime}

object UnionFieldEvolutionTest {
  type Amount = Either[String, BigDecimal]
  case class Payment(value: Amount)
  case class Reversed(value: Either[BigDecimal, String])
  case class TwoPrices(value: Either[BigDecimal, BigDecimal])
  case class Payments(value: Map[String, List[Option[Amount]]])
  case class Balance(value: Either[Boolean, BigDecimal])
  case class Label(value: Either[String, Int])
  case class Price(value: BigDecimal = BigDecimal("1.00"))
  case class OptionalPrice(value: Option[BigDecimal])
  case class Time(value: Either[String, Instant])
  case class Clock(value: Either[String, LocalTime])
  case class Envelope(value: Time = Time(Left("default")))
  case class Reading(value: Double = -1.0)
  case class Result(value: Either[String, Double] = Left("default"))
  case class Wide(value: Either[Long, Double])
  case class WideFloat(value: Either[Long, Float])
  case class Optional(value: Option[Double])
  case class Nested(value: Wide = Wide(Left(-1L)))
  case class Binary(value: Either[Array[Byte], BigDecimal])
  case class NumberOrTime(value: Either[Long, LocalTime])
  case class Text(value: String)
  case class OptionalText(value: Option[String])
  case class Texts(value: Map[String, List[Option[String]]])
  case class OptionalInt(value: Option[Int] = Some(42))
  case class OptionalInts(value: List[Option[Int]])
  case class OptionalMap(value: Map[String, Option[Int]])
  case class DateOrLong(value: Either[LocalDate, Long])
  case class LongOrDate(value: Either[Long, LocalDate])
  case class FloatOrDate(value: Either[Float, LocalDate])
  case class DoubleOrInstant(value: Either[Double, Instant])
  case class DoubleOrTime(value: Either[Double, LocalTime])
}

class UnionFieldEvolutionTest extends AnyFunSuite with Matchers {
  import UnionFieldEvolutionTest.*

  private val text = Schema.create(Schema.Type.STRING)
  private val decimal = LogicalTypes.decimal(8, 4).addToSchema(Schema.create(Schema.Type.BYTES))
  private val amount = new Conversions.DecimalConversion().toBytes(new java.math.BigDecimal("12.5000"),
    decimal, decimal.getLogicalType)

  private def record(field: Schema, value: Any): GenericData.Record = {
    val schema = Schema.createRecord("Written", null, null, false, java.util.List.of(new Schema.Field("value", field)))
    val row = new GenericData.Record(schema)
    row.put(0, value)
    row
  }

  test("a null-only writer supplies None, including in arrays and maps") {
    val empty = Schema.create(Schema.Type.NULL)
    val row = record(empty, null)
    FromRecord[OptionalInt](AvroSchema[OptionalInt]).from(row) shouldBe OptionalInt(None)
    Decoder[OptionalInt].strict.decode(AvroSchema[OptionalInt])(row) shouldBe OptionalInt(None)
    val read = Decoder[OptionalInts].strict.decode(AvroSchema[OptionalInts])
    val array = Schema.createArray(empty)
    read(record(array, java.util.Arrays.asList[AnyRef](null, null))) shouldBe OptionalInts(List(None, None))
    read(record(array, java.util.List.of[AnyRef]())) shouldBe OptionalInts(Nil)
    val items = java.util.Collections.singletonMap[String, AnyRef]("k", null)
    Decoder[OptionalMap].strict.decode(AvroSchema[OptionalMap])(record(Schema.createMap(empty), items)) shouldBe
      OptionalMap(Map("k" -> None))
  }

  test("an unannotated physical match takes priority over numeric widening on either side") {
    val day = LocalDate.ofEpochDay(7)
    val longFirst = FromRecord[LongOrDate](AvroSchema[LongOrDate])
    val dateFirst = Decoder[DateOrLong].strict.decode(AvroSchema[DateOrLong])
    val floatFirst = Decoder[FloatOrDate].strict.decode(AvroSchema[FloatOrDate])
    for (schema <- List(AvroSchema[Int], AvroSchema[Option[Int]], AvroSchema[Either[Double, Int]])) {
      val row = record(schema, 7)
      longFirst.from(row) shouldBe LongOrDate(Right(day))
      dateFirst(row) shouldBe DateOrLong(Left(day))
      floatFirst(row) shouldBe FloatOrDate(Right(day))
    }
    val instant = Instant.parse("2026-12-13T10:00:00Z")
    val read = Decoder[DoubleOrInstant].strict.decode(AvroSchema[DoubleOrInstant])
    read(record(AvroSchema[Long], instant.toEpochMilli)) shouldBe DoubleOrInstant(Right(instant))
  }

  test("a time that changed storage leaves the unannotated int available for widening") {
    val millis = LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT))
    val micros = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val prepared = record(Schema.createUnion(AvroSchema[Double], millis), null).getSchema
    val read = Decoder[DoubleOrTime].strict.decode(prepared)
    for (writer <- List(Schema.createUnion(AvroSchema[Int], micros), Schema.createUnion(micros, AvroSchema[Int]))) {
      read(record(writer, 7)) shouldBe DoubleOrTime(Left(7.0))
      read(record(writer, 42000L)) shouldBe DoubleOrTime(Right(LocalTime.ofNanoOfDay(42000000L)))
    }
    // With its own exact branch the double no longer needs the plain int.
    val all = Schema.createUnion(AvroSchema[Double], AvroSchema[Int], micros)
    read(record(all, 7.0)) shouldBe DoubleOrTime(Left(7.0))
    read(record(all, 7)) shouldBe DoubleOrTime(Right(LocalTime.ofNanoOfDay(7000000L)))
    read(record(all, 7000L)) shouldBe DoubleOrTime(Right(LocalTime.ofNanoOfDay(7000000L)))
  }

  test("a time side can also read a plain long when the other side is text") {
    val millis = LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT))
    val writer = Schema.createUnion(AvroSchema[Long], text, millis)
    val read = Decoder[Clock].strict.decode(AvroSchema[Clock])
    read(record(writer, 8L)) shouldBe Clock(Right(LocalTime.ofNanoOfDay(8L)))
    read(record(writer, 8)) shouldBe Clock(Right(LocalTime.ofNanoOfDay(8000000L)))
    read(record(writer, new Utf8("8"))) shouldBe Clock(Left("8"))
  }

  test("decimal bytes keep their scale beside a textual writer alternative") {
    val read = Decoder[Price].strict.decode(AvroSchema[Price])
    val bytes = Schema.create(Schema.Type.BYTES)
    // The byte for '1' is the unscaled integer 49.
    for (union <- List(Schema.createUnion(text, bytes), Schema.createUnion(bytes, text))) {
      read(record(union, ByteBuffer.wrap(Array[Byte](49)))) shouldBe Price(BigDecimal("0.49"))
      read(record(union, new Utf8("1.25"))) shouldBe Price(BigDecimal("1.25"))
    }
  }

  test("a delegating decoder keeps its transformation and selects the stored decimal representation") {
    val base = Decoder[BigDecimal]
    locally {
      given Decoder[BigDecimal] = new Decoder.Delegating[BigDecimal](base) {
        override def decode(schema: Schema): Any => BigDecimal = super.decode(schema).andThen(_ + 1)
      }
      val read = Decoder[Price].strict.decode(AvroSchema[Price])
      val mixed = Schema.createUnion(text, decimal)
      read(record(mixed, amount)) shouldBe Price(BigDecimal("13.5000"))
      read(record(mixed, new Utf8("1.25"))) shouldBe Price(BigDecimal("2.25"))
    }
  }

  test("an unsupported text alternative does not disable a custom binary decimal decoder") {
    given Decoder[BigDecimal] = BigDecimalBytesDecoder
    val read = Decoder[Price].strict.decode(AvroSchema[Price])
    val mixed = Schema.createUnion(text, decimal)
    read(record(mixed, amount)) shouldBe Price(BigDecimal("12.5000"))
    val error = intercept[Avro4sDecodingException](read(record(mixed, new Utf8("1.25"))))
    error.getMessage should include("1.25")
  }

  test("a decimal side accepts both bare bytes and a fixed decimal when the other side is text") {
    val fixed = LogicalTypes.decimal(8, 4).addToSchema(Schema.createFixed("Cash", null, "shop", 4))
    val plain = Schema.create(Schema.Type.BYTES)
    val right = Decoder[Payment].strict.decode(AvroSchema[Payment])
    val left = Decoder[Reversed].strict.decode(AvroSchema[Reversed])
    for (writer <- List(Schema.createUnion(plain, fixed), Schema.createUnion(fixed, text, plain))) {
      def check(value: AnyRef, expected: String): Unit = {
        val row = record(writer, value)
        right(row) shouldBe Payment(Right(BigDecimal(expected)))
        left(row) shouldBe Reversed(Left(BigDecimal(expected)))
      }
      check(ByteBuffer.wrap(Array[Byte](49)), "0.49")
      check(Array[Byte](49), "0.49")
      check(new GenericData.Fixed(fixed, Array[Byte](0, 0, 0, 49)), "0.0049")
      if (writer.getIndexNamed("string") != null) right(record(writer, new Utf8("49"))) shouldBe Payment(Left("49"))
    }
  }

  test("a nullable fixed decimal beside text keeps the writer scale") {
    val fixed = LogicalTypes.decimal(8, 4).addToSchema(Schema.createFixed("Amount", null, "test", 4))
    val value = new GenericData.Fixed(fixed, ByteBuffer.allocate(4).putInt(125000).array())
    val empty = Schema.create(Schema.Type.NULL)
    val read = FromRecord[OptionalPrice](AvroSchema[OptionalPrice])
    for (writer <- List(Schema.createUnion(empty, text, fixed), Schema.createUnion(fixed, text, empty))) {
      read.from(record(writer, null)) shouldBe OptionalPrice(None)
      read.from(record(writer, new Utf8("1.25"))) shouldBe OptionalPrice(Some(BigDecimal("1.25")))
      read.from(record(writer, value)) shouldBe OptionalPrice(Some(BigDecimal("12.5000")))
    }
  }

  test("each named fixed decimal, bytes and text use their own representation in one writer union") {
    val cents = LogicalTypes.decimal(8, 2).addToSchema(Schema.createFixed("Price", null, "a", 4))
    val mills = LogicalTypes.decimal(8, 3).addToSchema(Schema.createFixed("Price", null, "b", 4))
    val bytes = ByteBuffer.allocate(4).putInt(125000).array()
    for (prepared <- List(AvroSchema[Price], record(cents, null).getSchema);
         writer <- List(Schema.createUnion(text, cents, mills, decimal), Schema.createUnion(decimal, mills, cents, text))) {
      val read = Decoder[Price].strict.decode(prepared)
      val row = record(writer, null)
      def check(value: AnyRef, expected: String): Unit = {
        row.put(0, value)
        read(row) shouldBe Price(BigDecimal(expected))
      }
      check(new GenericData.Fixed(cents, bytes), "1250.00")
      check(new GenericData.Fixed(mills, bytes), "125.000")
      check(ByteBuffer.wrap(bytes), "12.5000")
      check(bytes, "12.5000")
      check("0.125", "0.125")
      row.put(0, new GenericData.Fixed(Schema.createFixed("Price", null, "other", 4), bytes))
      intercept[Avro4sDecodingException](read(row))
    }
  }

  test("a plain fixed datum cannot borrow another fixed type's scale") {
    val priced = LogicalTypes.decimal(8, 4).addToSchema(Schema.createFixed("Cash", null, "shop", 4))
    val plain = Schema.createFixed("Cash", null, "other", 4)
    val bytes = Array[Byte](0, 0, 0, 65)
    val other = new GenericData.Fixed(plain, bytes)
    val read = Decoder[Price].strict.decode(AvroSchema[Price])
    for (writer <- List(Schema.createUnion(priced, plain), Schema.createUnion(plain, priced))) {
      read(record(writer, new GenericData.Fixed(priced, bytes))) shouldBe Price(BigDecimal("0.0065"))
      intercept[Avro4sDecodingException](read(record(writer, other))).getMessage should include("other.Cash")
    }
    val cents = LogicalTypes.decimal(8, 2).addToSchema(Schema.createFixed("Cash", null, "shop", 4))
    val fixedReader = Decoder[Price].strict.decode(record(cents, null).getSchema)
    for (writer <- List(plain, Schema.createUnion(plain, AvroSchema[Int]), Schema.createUnion(priced, plain))) {
      fixedReader(record(writer, other)) shouldBe Price(BigDecimal("0.65"))
    }
    val mixed = Schema.createUnion(priced, plain)
    fixedReader(record(mixed, new GenericData.Fixed(priced, bytes))) shouldBe Price(BigDecimal("0.0065"))
    val unknown = new GenericData.Fixed(Schema.createFixed("Cash", null, "unknown", 4), bytes)
    intercept[Avro4sDecodingException](fixedReader(record(mixed, unknown))).getMessage should include("unknown.Cash")
  }

  test("a changed scale never reassigns the decimal or its text alternative, including under strict decoding") {
    val prepared = AvroSchema[Payment]
    val reversed = Schema.createUnion(decimal, text)
    for (decoder <- List(Decoder[Payment], Decoder[Payment].strict)) {
      val read = decoder.decode(prepared)
      for (schema <- List(Schema.createUnion(text, decimal), reversed, decimal)) {
        read(record(schema, amount)) shouldBe Payment(Right(BigDecimal("12.5000")))
      }
      // The unscaled decimal 65 is also the UTF-8 byte for A. Both wrong
      // branch choices would yield plausible values without a conversion error.
      read(record(reversed, ByteBuffer.wrap(Array[Byte](65)))) shouldBe Payment(Right(BigDecimal("0.0065")))
      read(record(reversed, new Utf8("42"))) shouldBe Payment(Left("42"))
      read(record(prepared.getField("value").schema(), amount)) shouldBe Payment(Right(BigDecimal("1250.00")))
    }
  }

  test("map values and nullable array elements retain their declared order and writer scale") {
    val choice = Schema.createUnion(decimal, Schema.create(Schema.Type.NULL), text)
    val raw = java.util.Arrays.asList[AnyRef](null, amount, new Utf8("paid"))
    val row = record(Schema.createMap(Schema.createArray(choice)), java.util.Map.of("a", raw))
    Decoder[Payments].strict.decode(AvroSchema[Payments])(row) shouldBe
      Payments(Map("a" -> List(None, Some(Right(BigDecimal("12.5000"))), Some(Left("paid")))))
  }

  test("a decimal side accepts text and fixed when the other side is boolean") {
    val flag = Schema.create(Schema.Type.BOOLEAN)
    val read = Decoder[Balance].strict.decode(AvroSchema[Balance])
    read(record(Schema.createUnion(text, flag), new Utf8("12.34"))) shouldBe Balance(Right(BigDecimal("12.34")))
    val fixed = LogicalTypes.decimal(8, 3).addToSchema(Schema.createFixed("Other", null, "test", 4))
    val mixed = Schema.createUnion(flag, text, fixed)
    read(record(mixed, new Utf8("12.34"))) shouldBe Balance(Right(BigDecimal("12.34")))
    read(record(mixed, new GenericData.Fixed(fixed, Array[Byte](0, 0, 0, 125)))) shouldBe Balance(Right(BigDecimal("0.125")))
    read(record(mixed, true)) shouldBe Balance(Left(true))
  }

  test("text keeps its Either side while distinct named fixed decimals supply their own scales") {
    val cents = LogicalTypes.decimal(8, 2).addToSchema(Schema.createFixed("Cash", null, "a", 4))
    val fine = LogicalTypes.decimal(8, 4).addToSchema(Schema.createFixed("Cash", null, "b", 4))
    val bytes = Array[Byte](0, 0, 0, 125)
    val right = Decoder[Payment].strict.decode(AvroSchema[Payment])
    val left = Decoder[Reversed].decode(AvroSchema[Reversed])
    for (writer <- List(Schema.createUnion(text, cents, fine), Schema.createUnion(fine, cents, text))) {
      val row = record(writer, new Utf8("1.25"))
      right(row) shouldBe Payment(Left("1.25"))
      left(row) shouldBe Reversed(Right("1.25"))
      for ((schema, expected) <- List(cents -> BigDecimal("1.25"), fine -> BigDecimal("0.0125"))) {
        row.put(0, new GenericData.Fixed(schema, bytes))
        right(row) shouldBe Payment(Right(expected))
        left(row) shouldBe Reversed(Left(expected))
      }
    }

    // Both sides could consume the same new branch. No name identifies one of them.
    val two = Decoder[TwoPrices].strict.decode(record(Schema.createUnion(cents, fine), null).getSchema)
    val different = LogicalTypes.decimal(8, 3).addToSchema(Schema.createFixed("Cash", null, "c", 4))
    intercept[Avro4sConfigurationException](two(record(different, new GenericData.Fixed(different, bytes))))
  }

  test("a decimal cannot supply a missing String branch just because its bytes are valid UTF-8") {
    val read = Decoder[Label].strict.decode(AvroSchema[Label])
    val written = Schema.createUnion(decimal, AvroSchema[Int])
    intercept[Avro4sDecodingException](read(record(written, ByteBuffer.wrap(Array[Byte](65)))))
  }

  test("a decimal is never treated as UTF-8 by a raw string field, even inside containers") {
    val fixed = LogicalTypes.decimal(8, 4).addToSchema(Schema.createFixed("Amount", null, "test", 4))
    for ((storage, raw) <- List(decimal -> ByteBuffer.wrap(Array[Byte](65)),
      fixed -> new GenericData.Fixed(fixed, Array[Byte](0, 0, 0, 65)))) {
      val reader = Decoder[Text].strict.decode(AvroSchema[Text])
      intercept[Avro4sConfigurationException](reader(record(storage, raw)))
      val nullable = Schema.createUnion(AvroSchema[None.type], storage)
      val field = Schema.createMap(Schema.createArray(nullable))
      val nested = record(field, java.util.Map.of("a", java.util.List.of(raw)))
      intercept[Avro4sConfigurationException](Decoder[Texts].strict.decode(AvroSchema[Texts])(nested))
    }
    val plain = Schema.create(Schema.Type.BYTES)
    Decoder[Text].strict.decode(AvroSchema[Text])(record(plain, ByteBuffer.wrap(Array[Byte](65)))) shouldBe Text("A")
  }

  test("wrapped options distinguish decimal storage from text in both reader orders") {
    val nil = AvroSchema[None.type]
    val mixed = Schema.createUnion(nil, text, decimal)
    val digits = ByteBuffer.wrap(Array[Byte](49, 49))
    val strings = Decoder[Option[String]]
    val prices = Decoder[Option[BigDecimal]]
    locally {
      given wrappedString: Decoder[Option[String]] = new Decoder.Delegating(strings)
      given wrappedPrice: Decoder[Option[BigDecimal]] = new Decoder.Delegating(prices)
      for (shape <- List(Schema.createUnion(nil, text), Schema.createUnion(text, nil))) {
        val reader = record(shape, null).getSchema
        val asText = Decoder[OptionalText].strict.decode(reader)
        val asPrice = Decoder[OptionalPrice].strict.decode(reader)
        asText(record(mixed, null)) shouldBe OptionalText(None)
        asText(record(mixed, "11")) shouldBe OptionalText(Some("11"))
        asPrice(record(mixed, "11")) shouldBe OptionalPrice(Some(BigDecimal(11)))
        for (writer <- List(mixed, decimal, Schema.createUnion(decimal, nil))) {
          intercept[Avro4sConfigurationException](asText(record(writer, digits)))
          asPrice(record(writer, digits)) shouldBe OptionalPrice(Some(BigDecimal("1.2593")))
        }
      }
    }
  }

  test("only the selected decimal branch is rejected when reading a union as text") {
    val fixed = LogicalTypes.decimal(8, 4).addToSchema(Schema.createFixed("Amount", null, "shop", 4))
    val plain = Schema.create(Schema.Type.BYTES)
    val raw = ByteBuffer.wrap(Array[Byte](65))
    val fixedValue = new GenericData.Fixed(fixed, Array[Byte](0, 0, 0, 65))
    val mixed = Schema.createUnion(text, decimal)
    val other = Schema.createUnion(fixed, plain, text)
    val base = Decoder[String]
    locally {
      given Decoder[String] = new Decoder.Delegating(base)
      val wrapped = Decoder[Text].strict.decode(AvroSchema[Text])
      wrapped(record(mixed, "ok")) shouldBe Text("ok")
      intercept[Avro4sConfigurationException](wrapped(record(mixed, raw)))
    }
    for (policy <- DecodingPolicy.values) {
      val read = Decoder[Text].withPolicy(policy).decode(AvroSchema[Text])
      read(record(mixed, new Utf8("A"))) shouldBe Text("A")
      intercept[Avro4sConfigurationException](read(record(mixed, raw)))
      intercept[Avro4sConfigurationException](read(record(mixed, Array[Byte](65))))
      read(record(other, raw)) shouldBe Text("A")
      intercept[Avro4sConfigurationException](read(record(other, fixedValue)))
    }
    val items = Schema.createUnion(AvroSchema[None.type], text, decimal)
    val writer = Schema.createMap(Schema.createArray(items))
    val read = Decoder[Texts].strict.decode(AvroSchema[Texts])
    read(record(writer, java.util.Map.of("a", java.util.Arrays.asList("A", null)))) shouldBe
      Texts(Map("a" -> List(Some("A"), None)))
    intercept[Avro4sConfigurationException](read(record(writer, java.util.Map.of("a", java.util.List.of(raw)))))
  }

  test("a logical value takes its matching alternative before a plain branch of the same physical type") {
    val fixed = LogicalTypes.decimal(8, 2).addToSchema(Schema.createFixed("Dec", null, "test", 4))
    val binary = record(Schema.createUnion(Schema.create(Schema.Type.BYTES), fixed), null).getSchema
    Decoder[Binary].strict.decode(binary)(record(decimal, amount)) shouldBe Binary(Right(BigDecimal("12.5000")))

    val millis = LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT))
    val micros = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val clock = LocalTime.ofNanoOfDay(42000000L)
    val longFirst = record(Schema.createUnion(AvroSchema[Long], millis), null).getSchema
    Decoder[NumberOrTime].strict.decode(longFirst)(record(Schema.createUnion(micros, text), 42000L)) shouldBe
      NumberOrTime(Right(clock))
    val textFirst = record(Schema.createUnion(text, millis), null).getSchema
    Decoder[Clock].strict.decode(textFirst)(record(Schema.createUnion(AvroSchema[Int], micros), 42000L)) shouldBe
      Clock(Right(clock))
  }

  test("an unreadable time unit affects only values on that side of an Either") {
    val timestamp = LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG))
    val written = Schema.createUnion(text, timestamp)
    val read = Decoder[Clock].strict.decode(AvroSchema[Clock])
    read(record(written, new Utf8("42"))) shouldBe Clock(Left("42"))
    intercept[Avro4sConfigurationException](read(record(written, 42L)))
    read(record(written, new Utf8("43"))) shouldBe Clock(Left("43"))
  }

  test("numeric widening preserves the 5.x Long side when an int could feed two alternatives") {
    val integer = AvroSchema[Int]
    val nullable = AvroSchema[Option[Int]]
    val both = Schema.createUnion(integer, AvroSchema[Long])
    val read = FromRecord[Wide](AvroSchema[Wide])
    val strict = Decoder[WideFloat].strict.decode(AvroSchema[WideFloat])
    val nested = Decoder[Nested].decode(record(AvroSchema[Wide], null).getSchema)
    for (field <- List(integer, nullable, both)) {
      val row = record(field, 7)
      read.from(row) shouldBe Wide(Left(7L))
      strict(row) shouldBe WideFloat(Left(7L))
      nested(record(row.getSchema, row)) shouldBe Nested(Wide(Left(7L)))
    }
    val optional = Schema.createUnion(Schema.create(Schema.Type.NULL), integer, AvroSchema[Long])
    Decoder[Optional].decode(AvroSchema[Optional])(record(optional, null)) shouldBe Optional(None)
  }

  test("timestamp and time branches use the written unit even when the physical type changes") {
    val micros = LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val millis = LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT))
    Decoder[Time].decode(AvroSchema[Time])(record(Schema.createUnion(micros, text), 1000001L)) shouldBe
      Time(Right(Instant.ofEpochSecond(1, 1000)))
    Decoder[Clock].decode(AvroSchema[Clock])(record(Schema.createUnion(millis, text), 42)) shouldBe
      Clock(Right(LocalTime.ofNanoOfDay(42000000L)))
  }

  test("present numbers widen before a record can substitute a Scala default") {
    val float = Schema.create(Schema.Type.FLOAT)
    val nullable = Schema.createUnion(Schema.create(Schema.Type.NULL), float)
    val read = Decoder[Reading].decode(AvroSchema[Reading])
    read(record(float, 1.5f)) shouldBe Reading(1.5)
    read(record(nullable, 1.5f)) shouldBe Reading(1.5)
    Decoder[Reading].decode(record(nullable, null).getSchema)(record(nullable, 1.5f)) shouldBe Reading(1.5)
    val choice = Schema.createUnion(Schema.create(Schema.Type.INT), text)
    val readResult = Decoder[Result].decode(AvroSchema[Result])
    readResult(record(choice, 7)) shouldBe Result(Right(7.0))
    readResult(record(choice, new Utf8("ok"))) shouldBe Result(Left("ok"))
  }

  test("a failed decoder preparation for a different storage type reaches the selected policy") {
    val decoder = Decoder[Price]
    val row = record(Schema.create(Schema.Type.LONG), 7L)
    val reader = AvroSchema[Price]
    decoder.decode(reader)(row) shouldBe Price()
    val checked = decoder.withPolicy(DecodingPolicy.RejectConfigurationErrors)
    intercept[Avro4sConfigurationException](checked.decode(reader)(row))
  }

  test("a compatible custom decoder can still widen using its own prepared schema") {
    given Decoder[Double] = new Decoder[Double] {
      def decode(schema: Schema): Any => Double = {
        require(schema.getType == Schema.Type.DOUBLE)
        _.asInstanceOf[java.lang.Number].doubleValue()
      }
    }
    val read = Decoder[Reading].decode(AvroSchema[Reading])
    read(record(AvroSchema[Int], 9)) shouldBe Reading(9.0)
  }

  test("configuration checks prevent an incompatible nested time schema from defaulting the entire record") {
    val wrong = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val inner = record(Schema.createUnion(text, wrong), 1000000L)
    val outer = record(inner.getSchema, inner)
    val prepared = record(AvroSchema[Time], null).getSchema
    val decoder = Decoder[Envelope]
    decoder.decode(prepared)(outer) shouldBe Envelope()
    val checked = decoder.withPolicy(DecodingPolicy.RejectConfigurationErrors)
    intercept[Avro4sConfigurationException](checked.decode(prepared)(outer))
  }
}
