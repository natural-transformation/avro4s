package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.schemas.TimestampNanosLogicalType
import org.apache.avro.{LogicalTypes, Schema}
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.time.{Instant, LocalDateTime, LocalTime, ZoneOffset}

class TemporalOverflowTest extends AnyFunSuite with Matchers {
  private val micros = LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG))
  private val nanos = TimestampNanosLogicalType.addToSchema(Schema.create(Schema.Type.LONG))

  private def direct[T](encoder: Encoder[T], schema: Schema, value: T): Long = {
    val out = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(out, null)
    encoder.directWriter(schema).write(value, binary)
    binary.flush()
    DecoderFactory.get().binaryDecoder(out.toByteArray, null).readLong()
  }

  private def instant(units: Long, perSecond: Long): Instant =
    Instant.ofEpochSecond(Math.floorDiv(units, perSecond), Math.floorMod(units, perSecond) * (1000000000L / perSecond))

  test("timestamp encoders retain every boundary value including negative seconds with fractions") {
    for ((schema, perSecond) <- List(micros -> 1000000L, nanos -> 1000000000L);
         units <- List(Long.MinValue, Long.MinValue + 1, -1000001L, -1L, 0L, 1L, Long.MaxValue - 1, Long.MaxValue)) {
      val value = instant(units, perSecond)
      val local = LocalDateTime.ofInstant(value, ZoneOffset.UTC)
      Encoder[Instant].encode(schema)(value) shouldBe Long.box(units)
      direct(Encoder[Instant], schema, value) shouldBe units
      Encoder[LocalDateTime].encode(schema)(local) shouldBe Long.box(units)
      direct(Encoder[LocalDateTime], schema, local) shouldBe units
      Decoder[Instant].decode(schema)(units) shouldBe value
      Decoder[LocalDateTime].decode(new Schema.Parser().parse(schema.toString))(units) shouldBe local
    }
  }

  test("timestamp encoders reject overflow instead of wrapping to another date") {
    for ((schema, perSecond) <- List(micros -> 1000000L, nanos -> 1000000000L)) {
      val unitNanos = 1000000000L / perSecond
      val outside = List(instant(Long.MinValue, perSecond).minusNanos(unitNanos),
        instant(Long.MaxValue, perSecond).plusNanos(unitNanos), Instant.MIN, Instant.MAX)
      for (value <- outside) {
        intercept[ArithmeticException](Encoder[Instant].encode(schema)(value))
        intercept[ArithmeticException](direct(Encoder[Instant], schema, value))
      }
      for (value <- outside.take(2).map(LocalDateTime.ofInstant(_, ZoneOffset.UTC))) {
        intercept[ArithmeticException](Encoder[LocalDateTime].encode(schema)(value))
        intercept[ArithmeticException](direct(Encoder[LocalDateTime], schema, value))
      }
    }
  }

  test("microsecond timestamps still discard sub-microsecond precision before the epoch") {
    val value = Instant.ofEpochSecond(-1, 999999999)
    Encoder[Instant].encode(micros)(value) shouldBe Long.box(-1)
    direct(Encoder[Instant], micros, value) shouldBe -1L
  }

  test("sentinel dates overflow the default nanoseconds but fit an explicit microsecond schema") {
    val default = AvroSchema[LocalDateTime]
    val wider = {
      given SchemaFor[LocalDateTime] = SchemaFor[LocalDateTime](micros)
      AvroSchema[LocalDateTime]
    }
    val codec = Encoder[LocalDateTime]
    val decode = Decoder[LocalDateTime].decode(new Schema.Parser().parse(wider.toString))
    for (date <- List("0001-01-01T00:00", "3000-01-01T00:00", "9999-12-31T00:00")) {
      val value = LocalDateTime.parse(date)
      intercept[ArithmeticException](codec.encode(default)(value))
      intercept[ArithmeticException](direct(codec, default, value))
      decode(codec.encode(wider)(value)) shouldBe value
      decode(direct(codec, wider, value)) shouldBe value
    }
  }

  test("time decoding rejects arithmetic overflow before constructing LocalTime") {
    val schema = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val decode = Decoder[LocalTime].decode(schema)
    decode(86399999999L) shouldBe LocalTime.of(23, 59, 59, 999999000)
    // This formerly wrapped to a small positive, valid number of nanoseconds.
    intercept[ArithmeticException](decode(18446744073709552L))
  }
}
