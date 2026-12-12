package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer
import java.sql.{Date, Timestamp}
import java.time.{Instant, LocalDate, LocalDateTime, LocalTime, OffsetDateTime, ZoneOffset}
import java.util.UUID

object DirectDecodeDifferentialTest {
  case class Prims(i: Int, l: Long, d: Double, f: Float, b: Boolean, by: Byte, s: Short)
  case class Strings(a: String, b: Utf8, c: CharSequence)
  case class Inner(name: String, count: Int)
  case class Options(i: Option[Int], s: Option[String], r: Option[Inner], l: Option[List[Int]])
  case class Outer(inner: Inner, list: List[Inner], deep: Option[Outer2])
  case class Outer2(inner: Inner)
  case class Annotated(@AvroName("wire_name") name: String,
                       @AvroTransient local: Option[Int],
                       @AvroTransient(useDefault = true) withDefault: Int = 42,
                       kept: Long)
  sealed trait Colour
  case object Red extends Colour
  case object Green extends Colour
  case object Blue extends Colour
  sealed trait Shape
  case class Circle(radius: Double) extends Shape
  case class Square(side: Int, label: Option[String]) extends Shape
  case class Drawing(colour: Colour, shapes: List[Shape], main: Shape)
  case class Collections(list: List[String], vector: Vector[Int], set: Set[Long], seq: Seq[Double],
                         ints: Array[Int], strings: Array[String], nested: List[List[Int]])
  case class Maps(strings: Map[String, String], records: Map[String, Inner], lists: Map[String, List[Int]])
  case class Logical(uuid: UUID, decimal: BigDecimal, instant: Instant, date: LocalDate, dateTime: LocalDateTime,
                     time: LocalTime, timestamp: Timestamp, sqlDate: Date, offset: OffsetDateTime)
  case class Bytes(array: Array[Byte], buffer: ByteBuffer, @AvroFixed(4) fixed: Array[Byte])
  case class Eithers(a: Either[String, Int], b: Either[Inner, Outer2])
  case class Tuples(pair: (Int, String), triple: (Long, Boolean, Inner))
  case class Custom(value: String)
  case class WithCustom(custom: Custom, list: List[Custom])
  case class Pair(first: Int, second: String)

  // Share derivations with the property tests. Each check still prepares its own functions.
  private[codecs] object Shared {
    given SchemaFor[Inner] = SchemaFor.derived[Inner]
    given Encoder[Inner] = Encoder.derived[Inner]
    given Decoder[Inner] = Decoder.derived[Inner]
    given SchemaFor[Outer2] = SchemaFor.derived[Outer2]
    given Encoder[Outer2] = Encoder.derived[Outer2]
    given Decoder[Outer2] = Decoder.derived[Outer2]
    given SchemaFor[Pair] = SchemaFor.derived[Pair]
    given Encoder[Pair] = Encoder.derived[Pair]
    given Decoder[Pair] = Decoder.derived[Pair]
  }
}

class DirectDecodeDifferentialTest extends AnyFunSuite with Matchers {
  import DirectDecodeDifferentialTest.*
  import DirectDecodeSupport.*

  import DirectDecodeDifferentialTest.Shared.given

  private def check[T](values: T*)(using schemaFor: SchemaFor[T], encoder: Encoder[T], decoder: Decoder[T]): Unit = {
    val schema = schemaFor.schema
    for (value <- values; blockSize <- List(0, 64)) {
      val (g, d) = both(value, schema, encoder, decoder, blockSize)
      d shouldBe g
    }
  }

  test("primitives, including extreme values") {
    check(
      Prims(0, 0L, 0.0, 0f, false, 0, 0),
      Prims(Int.MaxValue, Long.MinValue, Double.NaN, Float.PositiveInfinity, true, Byte.MinValue, Short.MaxValue),
      Prims(-1, 120045L, -0.0, 1.5f, true, 127, -32768))
  }

  test("strings: empty, non-ASCII, surrogate pairs and long") {
    val long = "x" * 20000 + "é"
    check(
      Strings("", new Utf8(""), ""),
      Strings("héllo wörld", new Utf8("日本語"), "ça va"),
      Strings("emoji 😀 𝄞 pairs", new Utf8("😀"), "𝄞"),
      Strings(long, new Utf8(long), long))
  }

  test("options of primitives, strings, records and lists") {
    check(
      Options(None, None, None, None),
      Options(Some(1), Some(""), Some(Inner("a", 1)), Some(Nil)),
      Options(Some(-5), Some("ü"), Some(Inner("", -1)), Some(List(1, 2, 3))))
  }

  test("nested records and lists of records") {
    check(
      Outer(Inner("a", 1), Nil, None),
      Outer(Inner("b", 2), List(Inner("c", 3), Inner("d", 4)), Some(Outer2(Inner("e", 5)))))
  }

  test("renamed and transient fields") {
    check(Annotated("name", Some(1), 7, 99L), Annotated("", None, 1, -1L))
  }

  test("sealed-trait enums and unions") {
    check(
      Drawing(Red, Nil, Circle(1.5)),
      Drawing(Blue, List(Square(2, None), Circle(0.0), Square(3, Some("x"))), Square(4, Some("y"))),
      Drawing(Green, List(Circle(-1)), Circle(2)))
  }

  test("lists, vectors, sets, seqs and arrays, empty and not") {
    check(
      Collections(Nil, Vector.empty, Set.empty, Nil, Array.empty, Array.empty, Nil),
      Collections(List("a", "b"), Vector.tabulate(100)(identity), Set(1L, 2L, 3L, 4L, 5L, 6L),
        Seq(1.0, 2.0), Array(1, 2, 3), Array("x", "", "z"), List(Nil, List(1), List(2, 3))))
  }

  test("maps of strings, records and lists, keeping the iteration order") {
    val many = (1 to 40).map(i => s"key-$i" -> s"value-$i").toMap
    check(
      Maps(Map.empty, Map.empty, Map.empty),
      Maps(Map("channel" -> "web", "campaign" -> "winter", "locale" -> "nl-NL"),
        Map("a" -> Inner("a", 1), "é" -> Inner("b", 2)), Map("x" -> Nil, "y" -> List(1, 2))),
      Maps(many, many.map((k, v) => k -> Inner(v, k.length)), Map("Aa" -> List(1), "BB" -> List(2))))
  }

  test("logical and temporal types") {
    check(
      Logical(UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), BigDecimal("298.49"),
        Instant.ofEpochMilli(1765200000123L), LocalDate.of(2024, 2, 29), LocalDateTime.of(2020, 1, 2, 3, 4, 5, 6000000),
        LocalTime.of(23, 59, 58, 1000000), Timestamp.from(Instant.ofEpochMilli(1000L)), Date.valueOf("2001-02-03"),
        OffsetDateTime.of(2020, 1, 1, 1, 1, 1, 0, ZoneOffset.ofHours(2))),
      Logical(new UUID(0L, 0L), BigDecimal("-0.01"), Instant.ofEpochMilli(0L), LocalDate.ofEpochDay(0),
        LocalDateTime.ofEpochSecond(0, 0, ZoneOffset.UTC), LocalTime.MIDNIGHT, new Timestamp(0L), new Date(0L),
        OffsetDateTime.of(1970, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)))
  }

  test("bytes, byte buffers and fixed") {
    check(
      Bytes(Array.empty, ByteBuffer.wrap(Array.empty), Array[Byte](1, 2, 3, 4)),
      Bytes(Array[Byte](-1, 0, 1), ByteBuffer.wrap(Array[Byte](5, 6)), Array[Byte](0, 0, 0, 0)))
  }

  test("eithers fall back and still match") {
    check(Eithers(Left("a"), Left(Inner("x", 1))), Eithers(Right(5), Right(Outer2(Inner("y", 2)))))
  }

  test("tuples") {
    check(Tuples((1, "one"), (2L, true, Inner("t", 3))))
  }

  test("a custom decoder without a direct reader uses the fallback") {
    given Encoder[Custom] = Encoder[String].contramap[Custom](_.value)
    given Decoder[Custom] = new Decoder[Custom] {
      override def decode(schema: Schema): Any => Custom = value => Custom("custom:" + value.toString)
    }
    given SchemaFor[Custom] = SchemaFor[String].forType[Custom]
    check(WithCustom(Custom("a"), List(Custom("b"), Custom(""))))
  }

  test("a schema whose field order differs from the case class") {
    val schema = AvroSchema[Pair]
    val reversed = org.apache.avro.SchemaBuilder.record(schema.getName).namespace(schema.getNamespace)
      .fields().requiredString("second").requiredInt("first").endRecord()
    val (g, d) = both(Pair(1001, "x"), reversed, Encoder[Pair], Decoder[Pair])
    d shouldBe g
    d shouldBe normalize(Pair(1001, "x"))
  }

  test("an extra schema field without a case class parameter is skipped") {
    val schema = AvroSchema[Pair]
    val wider = org.apache.avro.SchemaBuilder.record(schema.getName).namespace(schema.getNamespace)
      .fields().requiredInt("first").name("extra").`type`().array().items().stringType().noDefault()
      .requiredString("second").endRecord()
    val record = new org.apache.avro.generic.GenericData.Record(wider)
    record.put("first", 1)
    record.put("extra", java.util.List.of(new Utf8("a"), new Utf8("b")))
    record.put("second", new Utf8("two"))
    val out = new java.io.ByteArrayOutputStream()
    val enc = org.apache.avro.io.EncoderFactory.get().binaryEncoder(out, null)
    new org.apache.avro.generic.GenericDatumWriter[Any](wider).write(record, enc)
    enc.flush()
    direct(Decoder[Pair], wider, out.toByteArray) shouldBe generic(Decoder[Pair], wider, out.toByteArray)
  }
}
