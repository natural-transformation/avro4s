package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{Avro4sConfigurationException, Encoder, GenericFallbackWriter}
import org.apache.avro.{LogicalTypes, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer
import java.sql.Timestamp
import java.time.{Instant, LocalDate, OffsetDateTime, ZoneOffset}

/**
  * Every built-in encoder against the generic path: the direct writer must
  * write exactly the bytes of `encode(schema)` plus Avro's generic writer, through the
  * scratch encoder of a stream and through Avro's own buffered encoder.
  */
class DirectEncodeCoverageTest extends AnyFunSuite with Matchers {

  import DirectEncodeCoverageFixtures.*
  import DirectEncodeFixtures.*

  private def same[T](encoder: Encoder[T], schema: Schema, values: T*): Unit =
    values.foreach { value =>
      val expected = genericBytes(encoder, schema, value)
      withClue(s"value $value with schema $schema: ") {
        directBytes(encoder, schema, value) shouldBe expected
        directBufferedBytes(encoder, schema, value) shouldBe expected
      }
    }

  private def sameError[T](encoder: Encoder[T], schema: Schema, value: T): Unit = {
    val generic = intercept[Throwable](genericBytes(encoder, schema, value))
    val direct = intercept[Throwable](directBytes(encoder, schema, value))
    direct.getClass shouldBe generic.getClass
    direct.getMessage shouldBe generic.getMessage
  }

  test("records with more than 22 fields") {
    same(wide25Encoder, wide25Schema, (0 until 30).map(wide25)*)
    same(wide25Encoder, reversedFields(wide25Schema), wide25(4), wide25(9))
  }

  test("nested options, enums inside options, lists and maps, sets of enums and nested maps") {
    val empty = NestedOptions(Nil, None, None, None, None, Nil, Map.empty, Set.empty, Map.empty)
    val full = NestedOptions(
      List(Some(inner), None, Some(Inner(-1, "é"))),
      Some(List(Some("a"), None, Some(""))),
      Some(Map("a" -> Some(1), "b" -> None, "Aa" -> Some(2), "BB" -> None)),
      Some(Left(inner)),
      Some(Planet.Venus),
      List(Planet.Earth, Planet.Mercury, Planet.Earth),
      Map("x" -> Planet.Mercury, "y" -> Planet.Earth),
      Set(Planet.Venus, Planet.Earth),
      Map("outer" -> Map("a" -> 1, "b" -> 2), "Aa" -> Map.empty, "BB" -> Map("c" -> 3)))
    same(nestedOptionsEncoder, nestedOptionsSchema, empty, full,
      full.copy(optionOfList = Some(Nil), optionOfMap = Some(Map.empty), optionOfEither = Some(Right(Long.MinValue))))
  }

  test("Scala 3 enums and sealed trait enums on their own and in a union with null") {
    val planet = Encoder[Planet]
    val planetSchema = com.sksamuel.avro4s.AvroSchema[Planet]
    same(planet, planetSchema, Planet.values.toSeq*)
    same(Encoder[Option[Planet]], SchemaBuilder.unionOf.nullType.and.`type`(planetSchema).endUnion, None, Some(Planet.Earth))
  }

  test("sets keep the generic path and its merging of equal generic values") {
    val upper = Encoder[String].contramap[String](_.toUpperCase)
    val setEncoder = Encoder.given_Encoder_Set(using upper)
    val schema = SchemaBuilder.array.items.stringType
    setEncoder.directWriter(schema) shouldBe a[GenericFallbackWriter[?]]
    same(setEncoder, schema, Set.empty[String], Set("a", "A", "b"), Set.tabulate(100)(i => s"k${i % 9}-$i"))
    same(Encoder[Set[Inner]], SchemaBuilder.array.items(innerSchema), Set(inner, Inner(2, "b")))
  }

  test("maps of 0 to 200 entries, with keys that share a bucket or a hash") {
    val sameHash = (for (a <- Seq("Aa", "BB"); b <- Seq("Aa", "BB"); c <- Seq("Aa", "BB")) yield a + b + c).toList
    val schema = SchemaBuilder.map.values.intType
    for (n <- 0 to 200 by 1 if n <= 20 || n % 20 == 0) {
      same(Encoder[Map[String, Int]], schema, (0 until n).map(i => s"key-$i" -> i).toMap)
      same(Encoder[Map[String, Int]], schema, (0 until n).map(i => s"Aa$i" -> i).toMap ++ sameHash.take(n).zipWithIndex.toMap)
    }
    for (n <- 1 to sameHash.size) same(Encoder[Map[String, Int]], schema, sameHash.take(n).zipWithIndex.toMap, sameHash.reverse.take(n).zipWithIndex.toMap)
  }

  test("decimals beyond 18 digits and at the precision limit, BYTES and FIXED") {
    val bytes18 = LogicalTypes.decimal(18, 2).addToSchema(SchemaBuilder.builder.bytesType)
    val bytes19 = LogicalTypes.decimal(19, 0).addToSchema(SchemaBuilder.builder.bytesType)
    val bytes38 = LogicalTypes.decimal(38, 10).addToSchema(SchemaBuilder.builder.bytesType)
    val fixed9 = LogicalTypes.decimal(20, 4).addToSchema(SchemaBuilder.fixed("Dec9").size(9))
    val fixed16 = LogicalTypes.decimal(38, 10).addToSchema(SchemaBuilder.fixed("Dec16").size(16))
    val at18 = Seq(BigDecimal("9999999999999999.99"), BigDecimal("-9999999999999999.99"), BigDecimal("0.01"), BigDecimal("1.005"))
    val at19 = Seq(BigDecimal("9223372036854775807"), BigDecimal("-9223372036854775808"), BigDecimal("9999999999999999999"))
    val wide = Seq(BigDecimal("1234567890123456789012345678.0123456789"), BigDecimal("-0.0000000001"), BigDecimal(0))
    same(Encoder[BigDecimal], bytes18, at18*)
    same(Encoder[BigDecimal], bytes19, at19*)
    same(Encoder[BigDecimal], bytes38, wide*)
    same(Encoder[BigDecimal], fixed9, (at18 ++ Seq(BigDecimal("1234567890123456.7891"), BigDecimal("-0.0001")))*)
    same(Encoder[BigDecimal], fixed16, wide*)
    // Too many digits for the schema: the converter's error on both paths.
    sameError(Encoder[BigDecimal], bytes18, BigDecimal("99999999999999999.99"))
    sameError(Encoder[BigDecimal], fixed9, BigDecimal("1234567890123456789.1234"))
  }

  test("OffsetDateTime inside and outside the years the fast formatter handles") {
    val values = Seq(
      OffsetDateTime.of(2026, 12, 8, 13, 45, 30, 123000000, ZoneOffset.ofHours(2)),
      OffsetDateTime.of(0, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC),
      OffsetDateTime.of(9999, 12, 31, 23, 59, 59, 999999999, ZoneOffset.ofHoursMinutesSeconds(-5, -30, -15)),
      OffsetDateTime.of(10000, 1, 1, 0, 0, 0, 1, ZoneOffset.UTC),
      OffsetDateTime.of(-1, 6, 15, 12, 0, 0, 0, ZoneOffset.ofHours(-18)))
    same(Encoder[OffsetDateTime], SchemaBuilder.builder.stringType, values*)
  }

  test("LocalDate, java.sql.Date and Timestamp with their schemas and with other numeric schemas") {
    val dates = Seq(LocalDate.of(2026, 12, 8), LocalDate.of(1, 1, 1), LocalDate.of(1969, 12, 31), LocalDate.of(-5000, 3, 1))
    val sqlDates = Seq(java.sql.Date.valueOf("2026-12-08"), java.sql.Date.valueOf("1900-02-28"))
    val dateSchema = LogicalTypes.date().addToSchema(SchemaBuilder.builder.intType)
    for (schema <- Seq(dateSchema, SchemaBuilder.builder.longType, SchemaBuilder.builder.doubleType, SchemaBuilder.builder.floatType)) {
      same(Encoder[LocalDate], schema, dates*)
      same(Encoder[java.sql.Date], schema, sqlDates*)
    }
    val timestamps = Seq(new Timestamp(1765200000123L), new Timestamp(-1L), { val t = new Timestamp(0L); t.setNanos(123456789); t })
    same(Encoder[Timestamp], LogicalTypes.timestampMillis().addToSchema(SchemaBuilder.builder.longType), timestamps*)
    same(Encoder[Timestamp], LogicalTypes.timestampMicros().addToSchema(SchemaBuilder.builder.longType), timestamps*)
    same(Encoder[Instant], LogicalTypes.timestampMillis().addToSchema(SchemaBuilder.builder.longType), Instant.ofEpochMilli(-123456789L))
    same(Encoder[Option[LocalDate]], SchemaBuilder.unionOf.nullType.and.`type`(dateSchema).endUnion, Some(dates.head), None)
  }

  test("optional narrow numbers use the int branch on scratch and buffered encoders") {
    val withInt = SchemaBuilder.unionOf.nullType.and.intType.endUnion
    same(Encoder[Option[Short]], withInt, None, Some(3.toShort))
    same(Encoder[Option[Byte]], withInt, None, Some(Byte.MinValue))
  }

  test("values the generic writer cannot place in a union fail with the generic writer's error") {
    val withLong = SchemaBuilder.unionOf.nullType.and.longType.endUnion
    same(Encoder[Option[Short]], withLong, None)
    sameError(Encoder[Option[Short]], withLong, Some(3.toShort))
    // An Int in a union that only has a long.
    sameError(Encoder[Option[Int]], SchemaBuilder.unionOf.nullType.and.longType.endUnion, Some(3))
    sameError(Encoder[Either[String, Int]], SchemaBuilder.unionOf.stringType.and.longType.endUnion, Right(3))
  }

  test("fixed strings and fixed bytes: exact, short, and too long") {
    val fixed = SchemaBuilder.fixed("Eight").size(8)
    same(Encoder[String], fixed, "", "12345678", "é", "abc")
    sameError(Encoder[String], fixed, "123456789")
    same(Encoder[Array[Byte]], fixed, Array.emptyByteArray, Array.fill[Byte](8)(-1))
    same(Encoder[ByteBuffer], fixed, ByteBuffer.wrap(Array[Byte](1, 2, 3)))
    same(Encoder[Option[String]], SchemaBuilder.unionOf.nullType.and.`type`(fixed).endUnion, Some("ab"), None)
  }

  test("function encoders, contramap chains and custom encoders nested in records, options, lists, maps and unions") {
    same(withCustomEncoder, withCustomSchema, (0 until 12).map(withCustom)*)
    same(withCustomEncoder, reversedFields(withCustomSchema), withCustom(3), withCustom(4))
    same(moneyEncoder, SchemaBuilder.builder.longType, Money(0), Money(-5))
    same(walletEncoder, SchemaBuilder.builder.intType, Wallet(Money(7)))
    same(Encoder.given_Encoder_Option(using walletEncoder), SchemaBuilder.unionOf.nullType.and.longType.endUnion, Some(Wallet(Money(1))), None)
  }

  test("preparation errors are encode's errors") {
    def sameErrors[T](encoder: Encoder[T], schema: Schema): Unit = {
      val generic = intercept[Throwable](encoder.encode(schema))
      val direct = intercept[Throwable](encoder.directWriter(schema))
      direct.getClass shouldBe generic.getClass
      direct.getMessage shouldBe generic.getMessage
    }
    val string = SchemaBuilder.builder.stringType
    sameErrors(Encoder[List[Int]], string)
    sameErrors(Encoder[Set[Int]], string)
    sameErrors(Encoder[Array[Int]], string)
    sameErrors(Encoder[Map[String, Int]], string)
    sameErrors(Encoder[Either[String, Int]], string)
    sameErrors(Encoder[Option[Int]], SchemaBuilder.unionOf.intType.and.longType.endUnion)
    sameErrors(Encoder[Option[Int]], SchemaBuilder.unionOf.nullType.endUnion)
    sameErrors(Encoder[Option[Int]], SchemaBuilder.builder.intType)
    sameErrors(Encoder[(Int, String)], string)
    sameErrors(Encoder[java.time.LocalTime], SchemaBuilder.builder.longType)
    sameErrors(Encoder[Array[Byte]], string)
    sameErrors(Encoder[ByteBuffer], SchemaBuilder.builder.intType)
    sameErrors(Encoder[BigDecimal], SchemaBuilder.builder.intType)
    sameErrors(Encoder[Planet], string)
    sameErrors(shapeEncoder, string)
    sameErrors(shapeEncoder, SchemaBuilder.unionOf.nullType.and.intType.endUnion)
    // A record field whose type does not match its schema.
    val wrongField = SchemaBuilder.record("Inner").fields().requiredInt("x").name("name").`type`(SchemaBuilder.builder.intType).noDefault().endRecord()
    sameErrors(innerEncoder, wrongField)
    intercept[Avro4sConfigurationException](innerEncoder.directWriter(wrongField))
  }

  private val shapeEncoder: Encoder[Shape] = Encoder[Shape]
}
