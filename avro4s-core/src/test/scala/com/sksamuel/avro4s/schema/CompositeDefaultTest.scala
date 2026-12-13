package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.enums.DerivedEnumSafetyTest.{Shade, Shape, State}
import org.apache.avro.{AvroTypeException, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.time.LocalDate

object CompositeDefaultTest {
  case class Small(id: Int, b: Byte = -1, n: Short = 32767, date: LocalDate = LocalDate.ofEpochDay(-2))
  case class Item(name: String, n: Short, day: Option[LocalDate])
  val item = Item("old", 123, Some(LocalDate.ofEpochDay(7)))
  case class Basket(id: Int, items: List[Item] = List(item, item.copy(day = None)),
                    lookup: Map[String, Item] = Map("id" -> item),
                    nested: List[List[Short]] = List(List(2, 1), Nil))
  case class Choice(id: Int, text: Either[String, Int] = Left("ok"), count: Either[String, Int] = Right(3))
  case class Bytes(id: Int, data: List[Byte] = List(-1, 0, 3))
  case class Optional(id: Int, note: Option[Either[String, Int]] = Some(Right(7)))
  case class Numeric(n: Either[Int, Long] = Right(7L))
  case class Omitted(@AvroNoDefault n: Either[Int, Long] = Right(7L))
  case class NumericList(values: List[Either[Int, Long]] = List(Left(1), Right(7L)))
  case class Label(@AvroName("color") shade: Shade, @AvroTransient(useDefault = true) scratch: String = "fresh")
  case class Painted(id: Int, label: Label = Label(Shade.Dark),
                     tags: List[State] = List(State.Ready, State.Empty),
                     lookup: Map[String, Option[Shade]] = Map("dark" -> Some(Shade.Dark), "none" -> None))
  case class Drawing(shapes: List[Shape] = List(Shape.Disc(2)))
  sealed trait Payment
  @AvroName("BankCard") case class Card(amount: BigDecimal) extends Payment
  case class Cash(amount: BigDecimal) extends Payment
  case class PaymentFields(id: Int, first: Either[String, Payment] = Right(Card(BigDecimal("1.25"))),
                           other: Option[Payment] = Some(Cash(BigDecimal("2.50"))))
  case class WrongPayment(value: Either[String, Payment] = Right(Cash(BigDecimal("1.25"))))
  case class MixedPayments(values: List[Payment] = List(Card(1), Cash(2)))
  case class Settings(ids: Option[List[Int]] = Some(List(1)))
  case class NoIds(settings: Settings = Settings(None))

  // Keep the derivations next to the default expressions. This also lets
  // incremental compilation reuse them without expanding macros from TASTy.
  given SchemaFor[Basket] = SchemaFor.derived[Basket]
  given Decoder[Basket] = Decoder.derived[Basket]
}

class CompositeDefaultTest extends AnyFunSuite with Matchers {
  import CompositeDefaultTest.{given, *}

  private def check[T: SchemaFor: Decoder](expected: T): Unit = {
    val reader = new Schema.Parser().parse(AvroSchema[T].toString)
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val stream = AvroInputStream.binary[T](using Decoder[T].strict).from(Array[Byte](2)).build(writer, reader)
    try stream.iterator.next() shouldBe expected finally stream.close()
  }

  test("reader defaults for narrow integers and dates use Avro int values") {
    check(Small(1))
  }

  test("record and collection defaults are converted recursively") {
    check(Basket(1))
  }

  test("Either defaults preserve branch order and both sides still round trip") {
    check(Choice(1))
    val schema = AvroSchema[Choice]
    val out = new java.io.ByteArrayOutputStream()
    val stream = AvroOutputStream.binary(schema, Encoder[Choice]).to(out).build()
    val values = List(Choice(2), Choice(3, Right(4), Left("later")))
    try stream.write(values) finally stream.close()
    val input = AvroInputStream.binary[Choice].from(out.toByteArray).build(schema, schema)
    try input.iterator.toList shouldBe values finally input.close()
  }

  test("byte collections use the bytes schema, including negative bytes") {
    check(Bytes(1))
  }

  test("optional Either defaults preserve the null, left and right branches") {
    check(Optional(1))
    val schema = AvroSchema[Optional].getField("note").schema()
    schema shouldBe AvroSchema[Option[Either[String, Int]]]
  }

  test("a default that Avro would read on the wrong side of Either fails during derivation") {
    val error = intercept[AvroTypeException](AvroSchema[Numeric])
    error.getMessage should include("Numeric.n")
    error.getMessage should include("Right")
    error.getMessage should include("@AvroNoDefault")
    intercept[AvroTypeException](AvroSchema[NumericList])
    val omitted = AvroSchema[Omitted].getField("n")
    omitted.hasDefaultValue shouldBe false
    omitted.schema() shouldBe AvroSchema[Either[Int, Long]]
  }

  test("nested defaults retain field names, transient exclusions and derived enum symbols") {
    check(Painted(1))
  }

  test("nested enum defaults cannot discard case arguments") {
    intercept[Avro4sEncodingException](AvroSchema[Drawing])
  }

  test("record unions preserve the selected subtype and nested decimal bytes") {
    check(PaymentFields(1))
  }

  test("a nested default cannot silently become the first record with the same fields") {
    intercept[AvroTypeException](AvroSchema[WrongPayment])
    intercept[AvroTypeException](AvroSchema[MixedPayments])
  }

  test("a nested None cannot silently become an empty array in an array-first union") {
    intercept[AvroTypeException](AvroSchema[NoIds])
  }
}
