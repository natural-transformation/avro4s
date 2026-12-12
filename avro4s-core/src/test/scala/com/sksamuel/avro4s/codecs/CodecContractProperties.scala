package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.*
import org.scalacheck.{Gen, Prop, Properties}
import org.scalacheck.Arbitrary.arbitrary

import java.nio.ByteBuffer
import java.time.{Instant, LocalDate, LocalDateTime, LocalTime, OffsetDateTime, ZoneOffset}
import java.util.UUID

/** Check both directions against Apache Avro, so matching reader/writer bugs cannot cancel out. */
object CodecContractProperties extends Properties("Codec contracts") {
  private def roundTrip[T: SchemaFor: Encoder: Decoder](name: String, gen: Gen[T],
      same: (T, T) => Boolean = (a: T, b: T) => a == b): Unit = {
    val schema = AvroSchema[T]
    val writer = Encoder[T].directWriter(schema)
    property(name) = Prop.forAll(gen) { value =>
      val expected = write(Encoder[T], schema, value)
      val actual = rawBytes(writer.write(value, _))
      Prop.all(
        Prop(actual.sameElements(expected)) :| "wire bytes",
        Prop(same(direct(Decoder[T], schema, expected), value)) :| "direct read of Avro data",
        Prop(same(generic(Decoder[T], schema, actual), value)) :| "Avro read of direct data"
      )
    }
  }

  private val integers = Gen.frequency(3 -> arbitrary[Int], 1 -> Gen.oneOf(Int.MinValue, -1, 0, 1, Int.MaxValue))
  private val longs = Gen.frequency(3 -> arbitrary[Long], 1 -> Gen.oneOf(Long.MinValue, -1L, 0L, 1L, Long.MaxValue))
  private val text = Gen.frequency(3 -> Gen.alphaNumStr, 1 -> Gen.oneOf("", "\u0000", "é", "漢字", "🚲", "e\u0301", "a" * 8193))
  private val dates = Gen.choose(-100000, 100000).map(day => LocalDate.ofEpochDay(day.toLong))
  private val times = Gen.choose(0L, 86399999999999L).map(LocalTime.ofNanoOfDay)
  private val local = for { day <- dates; time <- times } yield LocalDateTime.of(day, time)
  private val bytes = Gen.listOf(arbitrary[Byte])

  roundTrip("boolean", arbitrary[Boolean])
  roundTrip("byte", arbitrary[Byte])
  roundTrip("short", arbitrary[Short])
  roundTrip("int", integers)
  roundTrip("long", longs)
  roundTrip[Float]("float including signed zero and NaN",
    Gen.oneOf(integers.map(java.lang.Float.intBitsToFloat), Gen.oneOf(0f, -0f, Float.NaN, Float.PositiveInfinity, Float.NegativeInfinity)),
    (a, b) => java.lang.Float.compare(a, b) == 0)
  roundTrip[Double]("double including signed zero and NaN",
    Gen.oneOf(longs.map(java.lang.Double.longBitsToDouble), Gen.oneOf(0d, -0d, Double.NaN, Double.PositiveInfinity, Double.NegativeInfinity)),
    (a, b) => java.lang.Double.compare(a, b) == 0)
  roundTrip("string", text)
  roundTrip("UUID", for { a <- longs; b <- longs } yield new UUID(a, b))
  roundTrip("instant", longs.map(Instant.ofEpochMilli))
  roundTrip("date", dates)
  roundTrip("local time", times)
  roundTrip("local date time", local)
  roundTrip("offset date time", for {
    dt <- local
    quarters <- Gen.choose(-72, 72)
  } yield OffsetDateTime.of(dt, ZoneOffset.ofTotalSeconds(quarters * 900)))
  roundTrip("decimal", Gen.choose(-99999999L, 99999999L).map(n => BigDecimal(n, 2)))
  roundTrip[Array[Byte]]("bytes", bytes.map(_.toArray), _.sameElements(_))
  roundTrip("byte buffer", bytes.map(bs => ByteBuffer.wrap(bs.toArray)))
  roundTrip("byte list", bytes)
  roundTrip("byte vector", bytes.map(_.toVector))
  roundTrip[Array[Int]]("int array", Gen.listOf(integers).map(_.toArray), _.sameElements(_))
  roundTrip("optional strings", Gen.option(text))
  roundTrip("optional list elements", Gen.listOf(Gen.option(integers)))
  roundTrip("vector", Gen.listOf(longs).map(_.toVector))
  roundTrip[Seq[Int]]("sequence", Gen.listOf(integers))
  roundTrip("set", Gen.listOf(integers).map(_.toSet))
  roundTrip("map with optional values", Gen.mapOf(Gen.zip(Gen.alphaNumStr, Gen.option(integers))))
  roundTrip[Either[Int, String]]("either", Gen.oneOf(integers.map(Left(_)), text.map(Right(_))))

  private final case class Key(value: Long)
  private given SchemaFor[Key] = SchemaFor[Long].forType[Key]
  private given Encoder[Key] = Encoder[Long].contramap[Key](_.value)
  private given Decoder[Key] = Decoder[Long].map(Key(_))
  roundTrip("mapped custom codec", longs.map(Key(_)))
}
