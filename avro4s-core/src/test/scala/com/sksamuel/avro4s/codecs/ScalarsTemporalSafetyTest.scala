package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.IsoOffsetDateTime
import com.sksamuel.avro4s.encoders.IntEncoder
import com.sksamuel.avro4s.schemas.TimestampNanosLogicalType
import org.apache.avro.util.Utf8
import org.apache.avro.{LogicalTypes, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.charset.StandardCharsets
import java.sql.Timestamp
import java.time.format.DateTimeFormatter
import java.time.{Instant, LocalDate, LocalDateTime, OffsetDateTime, ZoneOffset}
import scala.util.{Random, Try}

/**
  * Pins the temporal codecs against reference implementations. The OffsetDateTime codec does
  * not use the JDK formatter for the common texts. The other codecs are plain: their tests
  * pin the results.
  */
class ScalarsTemporalSafetyTest extends AnyFunSuite with Matchers {

  private val random = new Random(1208L)

  private val millisSchema = LogicalTypes.timestampMillis().addToSchema(SchemaBuilder.builder.longType)
  private val microsSchema = LogicalTypes.timestampMicros().addToSchema(SchemaBuilder.builder.longType)
  private val nanosSchema = TimestampNanosLogicalType.addToSchema(SchemaBuilder.builder.longType)

  private def longs: Seq[Long] =
    Seq(0L, 1L, -1L, 999L, -999L, 1000L, -1000L, 1000001L, -1000001L, Long.MaxValue, Long.MinValue,
      Int.MaxValue.toLong, Int.MinValue.toLong) ++ Seq.fill(2000)(random.nextLong()) ++
      Seq.fill(500)(random.nextInt().toLong)

  private def sameOutcome[A](actual: => A, expected: => A): Unit =
    (Try(actual), Try(expected)) match {
      case (scala.util.Success(a), scala.util.Success(e)) => a shouldBe e
      case (scala.util.Failure(a), scala.util.Failure(e)) =>
        a.getClass shouldBe e.getClass
        a.getMessage shouldBe e.getMessage
      case (a, e) => fail(s"outcome differs: actual $a, expected $e")
    }

  test("local and sql dates retain the same Integer within range and fail outside it") {
    val encodeLocalDate = Encoder[LocalDate].encode(AvroSchema[LocalDate])
    val oldLocalDate = IntEncoder.contramap[LocalDate](_.toEpochDay.toInt).encode(AvroSchema[LocalDate])
    val encodeDate = Encoder[java.sql.Date].encode(AvroSchema[java.sql.Date])
    Seq(LocalDate.of(2026, 12, 8), LocalDate.of(1970, 1, 1), LocalDate.of(1, 1, 1),
      LocalDate.ofEpochDay(Int.MinValue), LocalDate.ofEpochDay(Int.MaxValue), LocalDate.of(-500, 2, 28)).foreach { date =>
      val encoded = encodeLocalDate(date)
      encoded shouldBe a[java.lang.Integer]
      encoded shouldBe oldLocalDate(date)
    }
    val sqlDate = java.sql.Date.valueOf(LocalDate.of(2026, 12, 8))
    encodeDate(sqlDate) shouldBe java.lang.Integer.valueOf(sqlDate.toLocalDate.toEpochDay.toInt)
    Seq(LocalDate.MIN, LocalDate.MAX).foreach(day => intercept[ArithmeticException](encodeLocalDate(day)))
  }

  test("local dates decode from every integer shape, and reject others, as before") {
    val decode = Decoder[LocalDate].decode(AvroSchema[LocalDate])
    val old = Decoder.IntDecoder.map[LocalDate](i => LocalDate.ofEpochDay(i.toLong)).decode(AvroSchema[LocalDate])
    Seq[Any](20795, -1, 0, 5.toByte, 7.toShort, Int.MaxValue, 5L, "5", null).foreach { input =>
      sameOutcome(decode(input), old(input))
    }
  }

  test("instants and local date times encode exact Long values or reject overflow") {
    val instants = longs.map(l => Instant.ofEpochSecond(l % 100000000000L, Math.floorMod(l, 1000000000L)))
    Seq(millisSchema, microsSchema, nanosSchema).foreach { schema =>
      val encodeInstant = Encoder[Instant].encode(schema)
      val encodeLocal = Encoder[LocalDateTime].encode(schema)
      instants.foreach { instant =>
        def checked(value: BigInt): Long =
          if (value.isValidLong) value.longValue else throw new ArithmeticException("long overflow")
        val expected = schema match {
          case `millisSchema` => Try(instant.toEpochMilli)
          case `microsSchema` => Try(checked(BigInt(instant.getEpochSecond) * 1000000L + instant.getNano / 1000L))
          case _ => Try(checked(BigInt(instant.getEpochSecond) * 1000000000L + instant.getNano))
        }
        val local = LocalDateTime.ofInstant(instant, ZoneOffset.UTC)
        expected match {
          case scala.util.Success(n) =>
            encodeInstant(instant) shouldBe java.lang.Long.valueOf(n)
            encodeLocal(local) shouldBe java.lang.Long.valueOf(n)
          case scala.util.Failure(_: ArithmeticException) =>
            // HotSpot can omit the message of a frequently thrown overflow.
            intercept[ArithmeticException](encodeInstant(instant))
            intercept[ArithmeticException](encodeLocal(local))
          case scala.util.Failure(other) => throw other
        }
      }
    }
    val timestamp = Timestamp.from(Instant.ofEpochSecond(1765200000L, 123456789))
    Encoder[Timestamp].encode(millisSchema)(timestamp) shouldBe java.lang.Long.valueOf(timestamp.toInstant.toEpochMilli)
    an[Avro4sConfigurationException] should be thrownBy Encoder[Instant].encode(SchemaBuilder.builder.longType)
  }

  // A reference implementation of the local date time decoder.
  private def referenceLocalDateTime(schema: Schema, value: Any): LocalDateTime = {
    def ofMillis(millis: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC)
    def ofSeconds(seconds: Long, nanos: Long) = LocalDateTime.ofInstant(Instant.ofEpochSecond(seconds, nanos), ZoneOffset.UTC)
    (schema, value) match {
      case (`millisSchema`, l: Long) => ofMillis(l)
      case (`millisSchema`, i: Int) => ofMillis(i.toLong)
      case (`microsSchema`, l: Long) => ofSeconds(l / 1000000, l % 1000000 * 1000)
      case (`microsSchema`, i: Int) => ofSeconds(i / 1000000, i % 1000000 * 1000)
      case (_, l: Long) => ofSeconds(l / 1000000000, l % 1000000000)
      case _ => throw new IllegalStateException("not a reference case")
    }
  }

  test("local date times decode from longs and ints like the Instant based code") {
    Seq(millisSchema, microsSchema, nanosSchema).foreach { schema =>
      val decode = Decoder[LocalDateTime].decode(schema)
      longs.foreach { l =>
        sameOutcome(decode(l), referenceLocalDateTime(schema, l))
        if (schema ne nanosSchema) sameOutcome(decode(l.toInt), referenceLocalDateTime(schema, l.toInt))
      }
    }
  }

  private val isoFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

  private def randomOffsetDateTime(): OffsetDateTime = {
    val year = random.nextInt(10) match {
      case 0 => random.nextInt(40000) - 20000
      case 1 => Seq(0, 9999, 10000, -1)(random.nextInt(4))
      case _ => random.nextInt(10000)
    }
    val nano = random.nextInt(4) match {
      case 0 => 0
      case 1 => random.nextInt(1000) * 1000000
      case 2 => random.nextInt(1000000) * 1000
      case _ => random.nextInt(1000000000)
    }
    val offsetSeconds = random.nextInt(3) match {
      case 0 => 0
      case 1 => (random.nextInt(145) - 72) * 900
      case _ => random.nextInt(2 * 64800 + 1) - 64800
    }
    val date = LocalDate.of(year, 1, 1).plusDays(random.nextInt(366).toLong)
    OffsetDateTime.of(date.atTime(random.nextInt(24), random.nextInt(60), random.nextInt(60), nano),
      ZoneOffset.ofTotalSeconds(offsetSeconds))
  }

  test("offset date times encode to the same String as the ISO formatter") {
    val encode = Encoder[OffsetDateTime].encode(AvroSchema[OffsetDateTime])
    (1 to 5000).foreach { _ =>
      val value = randomOffsetDateTime()
      val encoded = encode(value)
      encoded shouldBe a[String]
      encoded shouldBe value.format(isoFormatter)
    }
  }

  test("the fast parser takes every text that the formatter writes for the years 0 to 9999") {
    val values = Iterator.continually(randomOffsetDateTime()).filter(v => v.getYear >= 0 && v.getYear <= 9999).take(3000)
    values.foreach { value =>
      val text = value.format(isoFormatter)
      IsoOffsetDateTime.parseOrNull(text) shouldBe value
      IsoOffsetDateTime.parseOrNull(text.getBytes(StandardCharsets.UTF_8), text.length) shouldBe value
    }
  }

  test("offset date times read only the used bytes of a reused Utf8") {
    val decode = Decoder[OffsetDateTime].decode(AvroSchema[OffsetDateTime])
    // Each first text is longer. What it leaves behind the second one would be a valid end of it.
    for ((first, second) <- Seq(
      "2031-03-04T05:06:07+05:30:45" -> "2031-03-04T05:06:07+05:30",
      "2031-03-04T05:06:07+05:30" -> "2031-03-04T05:06:07+05")) {
      val utf8 = new Utf8(first.getBytes(StandardCharsets.UTF_8))
      decode(utf8) shouldBe OffsetDateTime.parse(first, isoFormatter)
      // As Avro's BinaryDecoder.readString(old) reuses a Utf8.
      utf8.setByteLength(second.length)
      System.arraycopy(second.getBytes(StandardCharsets.UTF_8), 0, utf8.getBytes, 0, second.length)
      utf8.getBytes.length should be > utf8.getByteLength
      decode(utf8) shouldBe OffsetDateTime.parse(second, isoFormatter)
    }
  }

  test("offset date times decode Strings and Utf8s like the ISO formatter, values and errors") {
    val decode = Decoder[OffsetDateTime].decode(AvroSchema[OffsetDateTime])
    val fixedCases = Seq("2026-12-08T13:45:30Z", "2026-12-08t13:45:30z", "2026-12-08T13:45Z", "2026-12-08T13:45:30.Z",
      "2026-12-08T13:45:30.1234567891Z", "2026-12-08T24:00:00Z", "2026-02-29T10:00:00Z", "2024-02-29T10:00:00Z",
      "2026-12-08T13:45:60Z", "2026-12-08T13:45:30+18:00", "2026-12-08T13:45:30+18:30", "2026-12-08T13:45:30-18:00",
      "2026-12-08T13:45:30+02", "2026-12-08T13:45:30+0200", "2026-12-08T13:45:30+02:00:30", "2026-12-08T13:45:30-00:00",
      "2026-12-08T13:45:30+02:60", "2026-13-08T13:45:30Z", "2026-00-08T13:45:30Z", "2026-12-00T13:45:30Z",
      "+12026-12-08T13:45:30Z", "0000-01-01T00:00:00Z", "２０２６-12-08T13:45:30Z", "2026-12-08T13:45:30.5é", "", "x")
    val generated = (1 to 3000).map(_ => randomOffsetDateTime().format(isoFormatter))
    val mutated = generated.take(3000).map { text =>
      val chars = text.toCharArray
      chars(random.nextInt(chars.length)) = "0123456789+-:.TZtz é9"(random.nextInt(21))
      new String(chars)
    }
    (fixedCases ++ generated ++ mutated).foreach { text =>
      sameOutcome(decode(text), OffsetDateTime.parse(text, isoFormatter))
      sameOutcome(decode(new Utf8(text.getBytes(StandardCharsets.UTF_8))), OffsetDateTime.parse(text, isoFormatter))
    }
    // Quarter hour offsets are the JDK's shared instances, as the formatter returns them.
    Seq("+02:00", "-18:00", "+05:45", "Z").foreach { offset =>
      val text = s"2026-12-08T13:45:30$offset"
      decode(text).getOffset should be theSameInstanceAs OffsetDateTime.parse(text, isoFormatter).getOffset
    }
    val builder = new java.lang.StringBuilder("2026-12-08T13:45:30Z")
    decode(builder) shouldBe OffsetDateTime.parse(builder.toString, isoFormatter)
  }
}
