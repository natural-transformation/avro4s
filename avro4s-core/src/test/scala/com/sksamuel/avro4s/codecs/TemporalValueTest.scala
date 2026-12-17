package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroTypeException, LogicalTypes, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.time.{Instant, LocalDate, LocalTime, ZoneOffset}
import scala.util.Using

object TemporalValueTest {
  val millis = LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG))
  val micros = LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG))
  val nanos = new Schema.Parser().parse("""{"type":"long","logicalType":"timestamp-nanos"}""")
  val timeMillis = LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT))
  val timeMicros = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG))
  val timeNanos = new Schema.Parser().parse("""{"type":"long","logicalType":"nanos-of-the-day"}""")

  case class Clock(at: LocalTime)
  case class Schedule(times: List[Option[LocalTime]])
  case class Detail(at: Instant)
  case class OptionalDetail(at: Option[Instant])
  case class NumberOrInstant(at: Either[Int, Instant])
  case class Timeline(id: Int,
                      at: Instant = Instant.ofEpochSecond(1, 234567890),
                      previous: Option[Instant] = Some(Instant.ofEpochSecond(-1, 987654321)),
                      history: List[Detail] = List(Detail(Instant.ofEpochSecond(-2, 999999999))))
  case class Sentinels(min: Instant = Instant.MIN, max: Instant = Instant.MAX)
  case class TooLate(at: Instant = Instant.ofEpochSecond(10000000000L))
}

class TemporalValueTest extends AnyFunSuite with Matchers {
  import TemporalValueTest.*
  import DirectDecodeSupport.*

  test("reader defaults for scalar, optional and nested instants use each timestamp unit") {
    for ((unit, divisor) <- List(millis -> 1000000, micros -> 1000, nanos -> 1)) {
      given SchemaFor[Instant] = SchemaFor[Instant](unit)
      val reader = new Schema.Parser().parse(AvroSchema[Timeline].toString)
      val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
      val in = AvroInputStream.binary[Timeline](using Decoder[Timeline].strict).from(Array[Byte](2)).build(writer, reader)
      def rounded(nanos: Int) = nanos / divisor * divisor.toLong
      val expected = Timeline(1, Instant.ofEpochSecond(1, rounded(234567890)),
        Some(Instant.ofEpochSecond(-1, rounded(987654321))),
        List(Detail(Instant.ofEpochSecond(-2, rounded(999999999)))))
      withClue(unit.toString) { Using.resource(in)(_.iterator.toList) shouldBe List(expected) }
    }
  }

  test("legacy millisecond sentinels keep their endpoints and nanosecond overflow identifies the field") {
    val sentinels = AvroSchema[Sentinels]
    sentinels.getField("min").defaultVal() shouldBe Long.box(Long.MinValue)
    sentinels.getField("max").defaultVal() shouldBe Long.box(Long.MaxValue)
    for (unit <- List(micros, nanos); sentinel <- List(Instant.MIN, Instant.MAX)) {
      intercept[ArithmeticException](DefaultResolver(sentinel, unit))
    }
    val error = intercept[AvroTypeException] {
      given SchemaFor[Instant] = SchemaFor[Instant](nanos)
      AvroSchema[TooLate]
    }
    error.getMessage should include("TooLate.at")
    error.getCause shouldBe an[ArithmeticException]
  }

  test("dates beyond either Avro int boundary cannot wrap on a generic or direct write") {
    def rejects[T: Encoder: SchemaFor](value: T): Unit = {
      val schema = AvroSchema[T]
      intercept[ArithmeticException](Encoder[T].encode(schema)(value))
      intercept[ArithmeticException](rawBytes(Encoder[T].directWriter(schema).write(value, _)))
    }
    rejects(LocalDate.ofEpochDay(Int.MinValue.toLong - 1))
    val beyond = LocalDate.ofEpochDay(Int.MaxValue.toLong + 1)
    rejects(beyond)
    rejects(java.sql.Date.valueOf(beyond))
  }

  test("time-millis uses an Integer and keeps the scalar bytes at the end of the day") {
    val encoder = Encoder[LocalTime]
    val value = LocalTime.MAX
    val expected = rawBytes(_.writeInt(86399999))
    encoder.encode(timeMillis)(value).getClass shouldBe classOf[java.lang.Integer]
    write(encoder, timeMillis, value) shouldBe expected
    rawBytes(encoder.directWriter(timeMillis).write(value, _)) shouldBe expected
    Decoder[LocalTime].decode(timeMillis)(Long.box(86399999L)) shouldBe LocalTime.of(23, 59, 59, 999000000)
  }

  test("raw times use the selected writer branch even when the reader already matches one unit") {
    def clock(field: Schema): Schema =
      SchemaBuilder.record("Clock").fields().name("at").`type`(field).noDefault().endRecord()
    for (prepared <- List(timeMillis, timeMicros, timeNanos)) {
      val read = Decoder[Clock].strict.decode(clock(prepared))
      for ((fine, factor) <- List(timeMicros -> 1000L, timeNanos -> 1L);
           union <- List(Schema.createUnion(timeMillis, fine), Schema.createUnion(fine, timeMillis))) {
        val writer = clock(union)
        read(recordOf(writer, "at" -> 42)) shouldBe Clock(LocalTime.ofNanoOfDay(42000000L))
        read(recordOf(writer, "at" -> 42L)) shouldBe Clock(LocalTime.ofNanoOfDay(42L * factor))
        // A whole day is invalid in milliseconds, but would fit in either finer unit.
        intercept[java.time.DateTimeException](read(recordOf(writer, "at" -> 86400000)))
      }
    }
  }

  test("mixed time units and nulls retain their meaning in one raw array") {
    val read = FromRecord[Schedule](AvroSchema[Schedule])
    val items = java.util.Arrays.asList[AnyRef](Long.box(42L), null, Int.box(42))
    for ((fine, factor) <- List(timeMicros -> 1000L, timeNanos -> 1L)) {
      val union = Schema.createUnion(fine, AvroSchema[None.type], timeMillis)
      val writer = SchemaBuilder.record("Schedule").fields().name("times").`type`(Schema.createArray(union)).noDefault().endRecord()
      read.from(recordOf(writer, "times" -> items)) shouldBe Schedule(List(
        Some(LocalTime.ofNanoOfDay(42L * factor)), None, Some(LocalTime.ofNanoOfDay(42000000L))))
    }
  }

  test("plain storage inherits the reader unit beside an annotated time, including through a decorator") {
    def clock(field: Schema): Schema =
      SchemaBuilder.record("Clock").fields().name("at").`type`(field).noDefault().endRecord()
    def check(using Decoder[LocalTime]): Unit = {
      val writer = clock(Schema.createUnion(AvroSchema[Long], timeMillis))
      val read = Decoder[Clock].strict.decode(AvroSchema[Clock])
      read(recordOf(writer, "at" -> 8L)) shouldBe Clock(LocalTime.ofNanoOfDay(8L))
      read(recordOf(writer, "at" -> 8)) shouldBe Clock(LocalTime.ofNanoOfDay(8000000L))
      val reverse = clock(Schema.createUnion(timeMicros, AvroSchema[Int]))
      val millis = Decoder[Clock].strict.decode(clock(timeMillis))
      millis(recordOf(reverse, "at" -> 8)) shouldBe Clock(LocalTime.ofNanoOfDay(8000000L))
      millis(recordOf(reverse, "at" -> 8L)) shouldBe Clock(LocalTime.ofNanoOfDay(8000L))
    }
    check
    check(using new Decoder.Delegating(Decoder[LocalTime]))
  }

  private def atSchema(field: Schema): Schema =
    SchemaBuilder.record("Written").fields().name("at").`type`(field).noDefault().endRecord()

  private def writerOrders(a: Schema, b: Schema): List[Schema] =
    List(Schema.createUnion(a, b), Schema.createUnion(b, a)).map(atSchema)

  test("local timestamps retain their matching reader unit both alone and beside text") {
    val units = List((millis, LogicalTypes.localTimestampMillis(), 1000L),
      (micros, LogicalTypes.localTimestampMicros(), 1000000L),
      (nanos, LogicalTypes.localTimestampNanos(), 1000000000L))
    for ((unit, logical, second) <- units) {
      val local = logical.addToSchema(Schema.create(Schema.Type.LONG))
      val read = Decoder[Detail].strict.decode(atSchema(unit))
      for (writer <- atSchema(local) :: writerOrders(AvroSchema[String], local)) {
        read(recordOf(writer, "at" -> second)) shouldBe Detail(Instant.ofEpochSecond(1))
      }
    }
    val localMicros = LogicalTypes.localTimestampMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val readMillis = Decoder[Detail].strict.decode(AvroSchema[Detail])
    for (writer <- atSchema(localMicros) :: writerOrders(AvroSchema[String], localMicros)) {
      intercept[Avro4sConfigurationException](readMillis(recordOf(writer, "at" -> 1000L)))
    }
  }

  test("a custom Instant decoder can read a date branch using its own schema") {
    given Decoder[Instant] = new Decoder[Instant] {
      def decode(schema: Schema): Any => Instant =
        if (schema.getProp("logicalType") == "date") {
          case days: Int => LocalDate.ofEpochDay(days.toLong).atStartOfDay(ZoneOffset.UTC).toInstant
        } else Decoder.InstantDecoder.decode(schema)
    }
    for (policy <- DecodingPolicy.values) {
      val read = Decoder[Detail].withPolicy(policy).decode(AvroSchema[Detail])
      for (writer <- writerOrders(AvroSchema[LocalDate], millis)) {
        read(recordOf(writer, "at" -> 1)) shouldBe Detail(Instant.ofEpochSecond(86400))
        read(recordOf(writer, "at" -> 1L)) shouldBe Detail(Instant.ofEpochMilli(1))
      }
    }
  }

  test("a plain int uses the reader's unit while a neighbouring long keeps its microseconds") {
    val instant = Decoder[Detail].strict.decode(AvroSchema[Detail])
    val clock = Decoder[Clock].strict.decode(AvroSchema[Clock])
    val choice = Decoder[NumberOrInstant].strict.decode(AvroSchema[NumberOrInstant])
    for (writer <- writerOrders(AvroSchema[Int], micros)) {
      val plain = recordOf(writer, "at" -> 7)
      val stamped = recordOf(writer, "at" -> 7L)
      instant(plain) shouldBe Detail(Instant.ofEpochMilli(7))
      instant(stamped) shouldBe Detail(Instant.ofEpochSecond(0, 7000))
      choice(plain) shouldBe NumberOrInstant(Left(7))
      choice(stamped) shouldBe NumberOrInstant(Right(Instant.ofEpochSecond(0, 7000)))
    }
    for (writer <- writerOrders(AvroSchema[Int], timeMicros)) {
      clock(recordOf(writer, "at" -> 7)) shouldBe Clock(LocalTime.ofNanoOfDay(7))
      clock(recordOf(writer, "at" -> 7L)) shouldBe Clock(LocalTime.ofNanoOfDay(7000))
    }
  }

  test("wrapped optional instants keep the selected unit and apply the decoder override once") {
    val base = Decoder[Option[Instant]]
    def shift(value: Option[Instant]): Option[Instant] = value.map(_.plusSeconds(1))
    val decorated = new Decoder.Delegating[Option[Instant]](base) {
      override def decode(schema: Schema): Any => Option[Instant] = super.decode(schema).andThen(shift)
    }
    val subclass = new decoders.OptionDecoder[Instant](Decoder[Instant]) {
      override def decode(schema: Schema): Any => Option[Instant] = super.decode(schema).andThen(shift)
    }
    val unionOnly = new Decoder[Option[Instant]] {
      def decode(schema: Schema): Any => Option[Instant] = {
        require(schema.isUnion && schema.isNullable)
        base.decode(schema).andThen(shift)
      }
    }
    val writer = atSchema(Schema.createUnion(AvroSchema[None.type], AvroSchema[Int], micros))
    for (decoder <- List(decorated, subclass, unionOnly); policy <- DecodingPolicy.values) {
      given Decoder[Option[Instant]] = decoder
      val read = Decoder[OptionalDetail].withPolicy(policy).decode(AvroSchema[OptionalDetail])
      read(recordOf(writer, "at" -> 7)) shouldBe OptionalDetail(Some(Instant.ofEpochSecond(1, 7000000)))
      read(recordOf(writer, "at" -> 7L)) shouldBe OptionalDetail(Some(Instant.ofEpochSecond(1, 7000)))
      read(recordOf(writer, "at" -> null)) shouldBe OptionalDetail(None)
    }
  }

  test("a date cannot inherit the reader's time unit, but the other branch remains readable") {
    val policy = DecodingPolicy.RejectConfigurationErrors
    val instant = Decoder[Detail].withPolicy(policy).decode(AvroSchema[Detail])
    val clock = Decoder[Clock].withPolicy(policy).decode(AvroSchema[Clock])
    for (writer <- writerOrders(AvroSchema[LocalDate], micros)) {
      intercept[Avro4sConfigurationException](instant(recordOf(writer, "at" -> 7)))
      instant(recordOf(writer, "at" -> 7L)) shouldBe Detail(Instant.ofEpochSecond(0, 7000))
    }
    for (writer <- writerOrders(AvroSchema[LocalDate], timeMicros)) {
      intercept[Avro4sConfigurationException](clock(recordOf(writer, "at" -> 7)))
      clock(recordOf(writer, "at" -> 7L)) shouldBe Clock(LocalTime.ofNanoOfDay(7000))
    }
    // With no matching time branch, a date still has a unit of its own.
    for (writer <- writerOrders(AvroSchema[LocalDate], AvroSchema[Boolean])) {
      intercept[Avro4sConfigurationException](instant(recordOf(writer, "at" -> 7)))
      intercept[Avro4sConfigurationException](clock(recordOf(writer, "at" -> 7)))
    }
  }

  test("optional millisecond times write the int union tag") {
    given SchemaFor[LocalTime] = SchemaFor[LocalTime](timeMillis)
    val schema = AvroSchema[Option[LocalTime]]
    val expected = rawBytes { out =>
      out.writeIndex(1)
      out.writeInt(1)
    }
    val value = Some(LocalTime.ofNanoOfDay(1999999))
    val encoder = Encoder[Option[LocalTime]]
    write(encoder, schema, value) shouldBe expected
    rawBytes(encoder.directWriter(schema).write(value, _)) shouldBe expected
  }
}
