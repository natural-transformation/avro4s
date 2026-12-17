package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{Encoder, GenericFallbackWriter, ImmutableRecord}
import org.apache.avro.{LogicalTypes, Schema, SchemaBuilder}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.sql.Timestamp
import java.time.{Instant, LocalDate, LocalDateTime, LocalTime, OffsetDateTime, ZoneOffset}
import java.util.UUID

/**
  * The direct path must write exactly the bytes of the generic path: `encode(schema)` and
  * then Avro's GenericDatumWriter. Every case compares both, through the scratch
  * encoder the streams use and through Avro's own buffered encoder.
  */
class DirectEncodeDifferentialTest extends AnyFunSuite with Matchers {

  import DirectEncodeFixtures.*

  private def same[T](encoder: Encoder[T], schema: Schema, values: T*): Unit =
    values.foreach { value =>
      val expected = genericBytes(encoder, schema, value)
      withClue(s"value $value with schema $schema: ") {
        directBytes(encoder, schema, value) shouldBe expected
        directBufferedBytes(encoder, schema, value) shouldBe expected
      }
    }

  private val int = SchemaBuilder.builder.intType
  private val long = SchemaBuilder.builder.longType
  private val float = SchemaBuilder.builder.floatType
  private val double = SchemaBuilder.builder.doubleType

  test("a checked long rejects narrowing overflow and keeps the long branch in a reversed Either") {
    given Encoder[Long] = Encoder.checkedLong
    for (n <- Seq(Int.MinValue.toLong, 0L, Int.MaxValue.toLong))
      directBytes(Encoder[Long], int, n) shouldBe genericBytes(Encoder[Int], int, n.toInt)
    for (n <- Seq(Int.MinValue.toLong - 1, 5000000000L)) {
      intercept[ArithmeticException](genericBytes(Encoder[Long], int, n))
      intercept[ArithmeticException](directBytes(Encoder[Long], int, n))
    }
    val value: Either[Int, Long] = Right(5000000000L)
    val schema = Schema.createUnion(long, int)
    val expected = DirectDecodeSupport.rawBytes { out => out.writeIndex(0); out.writeLong(5000000000L) }
    genericBytes(Encoder[Either[Int, Long]], schema, value) shouldBe expected
    directBytes(Encoder[Either[Int, Long]], schema, value) shouldBe expected
  }

  test("primitives in a record, including extreme values") {
    same(primsEncoder, primsSchema,
      Prims(0, 0L, 0, 0, 0.0, 0f, false),
      Prims(Int.MaxValue, Long.MaxValue, Short.MaxValue, Byte.MaxValue, Double.MaxValue, Float.MaxValue, true),
      Prims(Int.MinValue, Long.MinValue, Short.MinValue, Byte.MinValue, Double.NegativeInfinity, Float.NaN, true),
      Prims(-1, 1234567890123L, -300, -7, -0.0, Float.MinPositiveValue, false))
  }

  test("a number writes with the schema's numeric type as the generic writer converts it") {
    val ints = Seq(0, 1, -1, 1001, Int.MaxValue, Int.MinValue)
    Seq(int, long, float, double).foreach(schema => same(Encoder[Int], schema, ints*))
    Seq(int, long, float, double).foreach(schema => same(Encoder[Long], schema, 0L, Long.MaxValue, Long.MinValue, 1L << 40))
    Seq(int, long, float, double).foreach(schema => same(Encoder[Double], schema, 1.5, Double.NaN, -1e300, 3e9))
    Seq(int, long, float, double).foreach(schema => same(Encoder[Float], schema, 1.5f, Float.NaN, -1e30f))
    Seq(int, long).foreach(schema => same(Encoder[Short], schema, Short.MinValue, 7.toShort))
    Seq(int, long).foreach(schema => same(Encoder[Byte], schema, Byte.MinValue, 7.toByte))
    same(Encoder[Boolean], SchemaBuilder.builder.booleanType, true, false)
  }

  test("strings: empty, ASCII up to and beyond the 63 char buffer, non-ASCII, surrogate pairs, lone surrogates") {
    strings.foreach { s =>
      same(stringsEncoder, stringsSchema, Strings(s, new Utf8(s), new StringBuilder(s)))
      same(Encoder[String], SchemaBuilder.builder.stringType, s)
      same(Encoder[String], SchemaBuilder.builder.bytesType, s)
    }
  }

  test("strings with a java String schema and with a FIXED schema") {
    val javaString = SchemaBuilder.builder.stringType
    javaString.addProp("avro.java.string", "String")
    same(Encoder[String], javaString, strings*)
    val fixed = SchemaBuilder.fixed("Code").size(16)
    same(Encoder[String], fixed, "", "abc", "éé", "x" * 16)
    same(fixedEncoder, fixedSchema, Fixed("", 1), Fixed("abcdefgh", 2), Fixed("é", 3))
  }

  test("options and nested records") {
    same(outerEncoder, outerSchema,
      Outer(inner, None, Nil, None),
      Outer(inner, Some(Inner(-5, "")), List(inner, Inner(2, "two")), Some("name")),
      Outer(Inner(0, "é"), Some(inner), List.fill(20)(inner), Some("")))
  }

  test("collections, including empty ones and sets whose generic values collide") {
    same(collsEncoder, collsSchema,
      Colls(Nil, Vector.empty, Seq.empty, Set.empty, Array.empty, Nil, Vector.empty),
      Colls(List("a", "b"), Vector(1, 2, 3), Seq(1L, 2L), Set("x"), Array(1.5), List(Nil, List(1)), Vector(inner)),
      Colls(strings.toList, Vector.tabulate(300)(i => i * 1000), (1L to 40L).toSeq, strings.toSet,
        Array.tabulate(70)(_.toDouble), List.fill(5)(List(1, 2)), Vector.fill(3)(inner)))
    val upper = Encoder[String].contramap[String](_.toUpperCase)
    val setEncoder = Encoder.given_Encoder_Set(using upper)
    val schema = SchemaBuilder.array.items.stringType
    same(setEncoder, schema, Set("a", "A", "b"), Set.tabulate(40)(i => s"k${i % 7}-$i"))
  }

  test("maps keep the entry order of the generic java.util.HashMap") {
    def map(n: Int) = (0 until n).map(i => s"key-$i" -> i).toMap
    val colliding = Map("Aa" -> 1, "BB" -> 2, "AaAa" -> 3, "BBBB" -> 4, "AaBB" -> 5, "BBAa" -> 6)
    val sizes = Seq(0, 1, 2, 3, 4, 5, 7, 8, 9, 12, 13, 50, 200)
    sizes.foreach { n =>
      same(mapsEncoder, mapsSchema, Maps(map(n), map(n).map((k, v) => k -> Option.when(v % 2 == 0)(k)), map(n).map((k, v) => k -> Inner(v, k))))
    }
    same(mapsEncoder, mapsSchema, Maps(colliding, Map("é" -> None, "" -> Some("")), Map.empty))
    // Nine keys in one HashMap bucket of a 16 slot table: the large map path.
    val sameBucket = Iterator.from(0).map(i => s"b$i").filter(k => (k.hashCode ^ (k.hashCode >>> 16)) % 16 == 0).take(9).toList
    same(mapsEncoder, mapsSchema, Maps(sameBucket.zipWithIndex.toMap, Map.empty, Map.empty))
    same(mapsEncoder, mapsSchema, Maps(sameBucket.take(8).zipWithIndex.toMap, Map.empty, Map.empty))
  }

  test("logical types: uuid, decimals, temporals") {
    same(logicalEncoder, logicalSchema,
      Logical(UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), BigDecimal("298.49"), Instant.ofEpochMilli(1765200000123L),
        LocalDate.of(2025, 12, 8), LocalTime.of(13, 45, 1, 123456789), LocalDateTime.of(2025, 12, 8, 13, 45, 1, 999),
        OffsetDateTime.of(2025, 12, 8, 13, 45, 1, 0, ZoneOffset.ofHours(2)), new Timestamp(1765200000123L), java.sql.Date.valueOf("2025-12-08")),
      Logical(new UUID(0L, 0L), BigDecimal("-0.5"), Instant.EPOCH, LocalDate.of(1900, 1, 1), LocalTime.MIDNIGHT,
        LocalDateTime.of(1969, 12, 31, 23, 59), OffsetDateTime.of(1969, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC), new Timestamp(0L), java.sql.Date.valueOf("1970-01-01")))
  }

  test("decimals with BYTES, FIXED and STRING schemas, and temporal precisions") {
    val bytes = LogicalTypes.decimal(12, 3).addToSchema(SchemaBuilder.builder.bytesType)
    val fixed = LogicalTypes.decimal(12, 3).addToSchema(SchemaBuilder.fixed("Dec").size(8))
    val string = SchemaBuilder.builder.stringType
    val decimals = Seq(BigDecimal(0), BigDecimal("1.23456"), BigDecimal("-99999.9"), BigDecimal("123456789.123"))
    Seq(bytes, fixed, string).foreach(schema => same(Encoder[BigDecimal], schema, decimals*))
    val micros = LogicalTypes.timestampMicros().addToSchema(SchemaBuilder.builder.longType)
    same(Encoder[Instant], micros, now, Instant.EPOCH, Instant.ofEpochSecond(-5, 1))
    same(Encoder[LocalDateTime], micros, LocalDateTime.of(2025, 1, 2, 3, 4, 5, 678901234))
    same(Encoder[LocalTime], LogicalTypes.timeMicros().addToSchema(SchemaBuilder.builder.longType), LocalTime.of(1, 2, 3, 456789))
    same(Encoder[LocalTime], LogicalTypes.timeMillis().addToSchema(SchemaBuilder.builder.intType), LocalTime.of(1, 2, 3, 456789))
  }

  test("bytes, byte buffers with an offset, read-only buffers and fixed bytes") {
    val buffer = ByteBuffer.wrap("0123456789".getBytes(StandardCharsets.US_ASCII), 2, 5).slice()
    same(bytesEncoder, bytesSchema,
      Bytes(Array.emptyByteArray, ByteBuffer.allocate(0), Nil, Vector.empty),
      Bytes(Array[Byte](1, -1, 0), buffer, List(1, 2), Vector(-128, 127)),
      Bytes(Array.fill(3000)(7), ByteBuffer.wrap(Array.fill(700)(3)).asReadOnlyBuffer(), List.fill(600)(9), Vector.fill(2)(0)))
    val fixed = SchemaBuilder.fixed("Four").size(4)
    same(Encoder[Array[Byte]], fixed, Array[Byte](1, 2), Array[Byte](1, 2, 3, 4))
    same(Encoder[ByteBuffer], fixed, ByteBuffer.wrap(Array[Byte](9, 8)))
  }

  test("eithers and tuples") {
    same(eithersEncoder, eithersSchema,
      Eithers(Left("left"), Left(inner), None),
      Eithers(Right(42), Right(Circle(1.5)), Some(Left("x"))),
      Eithers(Right(-1), Left(Inner(0, "")), Some(Right(Long.MaxValue))))
    same(tuplesEncoder, tuplesSchema,
      Tuples((1, "a"), ("b", 2L, true), (1, 2, 3, "c"), ("d", 4, 5L, 6.5, false)))
  }

  test("sealed trait unions, sealed trait enums and Scala 3 enums, also inside options and lists") {
    same(unionsEncoder, unionsSchema,
      Unions(Circle(1.0), Red, Planet.Mercury, None, None, Nil),
      Unions(Square(2, "sq"), Blue, Planet.Earth, Some(Circle(-0.5)), Some(Green), List(Circle(1), Square(3, ""), Circle(2))),
      Unions(Circle(0), Green, Planet.Venus, Some(Square(0, "é")), Some(Blue), List(Square(1, "a"))))
  }

  test("renamed and transient fields, and a schema whose field order differs from the case class") {
    same(annotatedEncoder, annotatedSchema, Annotated("x", 99, 5L), Annotated("", 0, -1L))
    same(innerEncoder, reversedFields(innerSchema), inner, Inner(-1, ""))
    same(outerEncoder, reversedFields(outerSchema), Outer(inner, Some(inner), List(inner), Some("n")))
  }

  test("a custom encoder keeps the generic path, also as a union branch and inside collections") {
    val custom: Encoder[Inner] = new Encoder[Inner] {
      def encode(schema: Schema): Inner => AnyRef = { value => ImmutableRecord(schema, Vector(Integer.valueOf(value.x * 2), new Utf8(value.name))) }
    }
    custom.directWriter(innerSchema) shouldBe a[GenericFallbackWriter[?]]
    same(custom, innerSchema, inner)
    val options = Encoder.given_Encoder_Option(using custom)
    same(options, SchemaBuilder.unionOf.nullType.and.`type`(innerSchema).endUnion, Some(inner), None)
    same(Encoder.given_Encoder_List(using custom), SchemaBuilder.array.items(innerSchema), List(inner, inner), Nil)
  }

  test("preparation fails with the generic path's error") {
    def sameError(direct: => Any, generic: => Any) = {
      val expected = intercept[Throwable](generic)
      val actual = intercept[Throwable](direct)
      actual.getClass shouldBe expected.getClass
      actual.getMessage shouldBe expected.getMessage
    }
    sameError(Encoder[String].directWriter(int), Encoder[String].encode(int))
    sameError(Encoder.given_Encoder_Option[String].directWriter(SchemaBuilder.builder.stringType),
      Encoder.given_Encoder_Option[String].encode(SchemaBuilder.builder.stringType))
    val missing = SchemaBuilder.record("Inner").fields().requiredInt("x").requiredString("unknown").endRecord()
    sameError(innerEncoder.directWriter(missing), innerEncoder.encode(missing))
    sameError(Encoder[BigDecimal].directWriter(int), Encoder[BigDecimal].encode(int))
    sameError(Encoder[Instant].directWriter(long), Encoder[Instant].encode(long))
    // A case class with a STRING schema fails on both paths.
    sameError(innerEncoder.directWriter(SchemaBuilder.builder.stringType), innerEncoder.encode(SchemaBuilder.builder.stringType))
  }

  test("a union branch the generic writer cannot resolve fails in the generic writer on both paths") {
    val unionWithLong = SchemaBuilder.unionOf.nullType.and.longType.endUnion
    val options = Encoder.given_Encoder_Option[Int]
    same(options, unionWithLong, None)
    val generic = intercept[Exception](genericBytes(options, unionWithLong, Some(1)))
    val direct = intercept[Exception](directBytes(options, unionWithLong, Some(1)))
    direct.getClass shouldBe generic.getClass
    direct.getMessage shouldBe generic.getMessage
  }

  test("decimal bytes around every two's complement length, and decimals that do not fit") {
    val schema = LogicalTypes.decimal(30, 2).addToSchema(SchemaBuilder.builder.bytesType)
    val unscaled = (0 to 70).flatMap(bits => Seq(BigInt(1) << bits, (BigInt(1) << bits) - 1, -(BigInt(1) << bits), -(BigInt(1) << bits) + 1))
    val values = unscaled.map(u => BigDecimal(u, 2)) ++ Seq(BigDecimal("0.005"), BigDecimal("-0.005"), BigDecimal("1.999"), BigDecimal(Long.MaxValue), BigDecimal(Long.MinValue))
    same(Encoder[BigDecimal], schema, values*)
    val small = LogicalTypes.decimal(4, 2).addToSchema(SchemaBuilder.builder.bytesType)
    val generic = intercept[Exception](genericBytes(Encoder[BigDecimal], small, BigDecimal("123.45")))
    val direct = intercept[Exception](directBytes(Encoder[BigDecimal], small, BigDecimal("123.45")))
    direct.getClass shouldBe generic.getClass
    direct.getMessage shouldBe generic.getMessage
  }

  test("uuids") {
    val random = new scala.util.Random(42)
    val uuids = Seq(new UUID(0L, 0L), new UUID(-1L, -1L), new UUID(Long.MinValue, Long.MaxValue), UUID.randomUUID()) ++
      Seq.fill(200)(new UUID(random.nextLong(), random.nextLong()))
    same(Encoder[UUID], LogicalTypes.uuid().addToSchema(SchemaBuilder.builder.stringType), uuids*)
    same(Encoder[UUID], SchemaBuilder.builder.stringType, uuids*)
  }
}
