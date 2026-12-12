package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroTypeException, LogicalTypes, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object SchemaDefaultResolutionTest {
  case class Invoice(id: Int, fee: BigDecimal = 0, credit: BigDecimal = BigDecimal("-12.345"),
                     extra: Option[BigDecimal] = Some(BigDecimal("1.28")))
  case class Price(id: Int, amount: BigDecimal = BigDecimal("-2.5"))
  case class OptionalPrice(id: Int, amount: Option[BigDecimal] = Some(BigDecimal("-2.5")))
  case class TooLarge(amount: BigDecimal = BigDecimal("1000000.00"))
  case class OptionalFixed(id: Int, data: Option[Array[Byte]] = Some(Array[Byte](1, 2, 3, 4)))
  case class Omitted(@AvroNoDefault amount: BigDecimal = BigDecimal("1000000.00"))
}

class SchemaDefaultResolutionTest extends AnyFunSuite with Matchers {
  import SchemaDefaultResolutionTest.*

  // The writer only knew id. Resolve the default through Avro after a JSON schema round trip.
  private def read[T: Decoder](derived: Schema): T = {
    val reader = new Schema.Parser().parse(derived.toString)
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val stream = AvroInputStream.binary[T].from(Array[Byte](2)).build(writer, reader)
    try stream.iterator.next() finally stream.close()
  }

  test("decimal defaults use the scale and signed unscaled bytes of the reader schema") {
    val schema = AvroSchema[Invoice]
    read[Invoice](schema) shouldBe Invoice(1, credit = BigDecimal("-12.35"))
    val branches = schema.getField("extra").schema().getTypes
    branches.get(0).getType shouldBe Schema.Type.NULL
    branches.get(1).getType shouldBe Schema.Type.BYTES
  }

  test("fixed decimals use signed bytes padded to the declared size") {
    val fixed = LogicalTypes.decimal(8, 3).addToSchema(Schema.createFixed("Amount", null, null, 4))
    given SchemaFor[BigDecimal] = SchemaFor[BigDecimal](fixed)
    read[Price](AvroSchema[Price]) shouldBe Price(1)
    val optional = AvroSchema[OptionalPrice]
    val branches = optional.getField("amount").schema().getTypes
    branches.get(0).getType shouldBe Schema.Type.NULL
    branches.get(1).getType shouldBe Schema.Type.FIXED
    read[OptionalPrice](optional) shouldBe OptionalPrice(1)
  }

  test("string decimal schemas keep their textual defaults") {
    given SchemaFor[BigDecimal] = BigDecimals.AsString
    val schema = AvroSchema[Price]
    schema.getField("amount").defaultVal() shouldBe "-2.5"
    read[Price](schema) shouldBe Price(1)
    val optional = AvroSchema[OptionalPrice]
    optional.getField("amount").schema().getTypes.get(0).getType shouldBe Schema.Type.STRING
    read[OptionalPrice](optional) shouldBe OptionalPrice(1)
  }

  test("a custom decimal-first option schema keeps the declared order") {
    val decimal = LogicalTypes.decimal(8, 2).addToSchema(Schema.create(Schema.Type.BYTES))
    val union = Schema.createUnion(decimal, Schema.create(Schema.Type.NULL))
    given SchemaFor[Option[BigDecimal]] = SchemaFor[Option[BigDecimal]](union)
    val schema = AvroSchema[OptionalPrice]
    schema.getField("amount").schema() shouldBe union
    read[OptionalPrice](schema) shouldBe OptionalPrice(1)
  }

  test("an ordinary optional byte array with a nonempty default still puts bytes first") {
    val schema = AvroSchema[OptionalFixed]
    schema.getField("data").schema().getTypes.get(0).getType shouldBe Schema.Type.BYTES
    read[OptionalFixed](schema).data.get shouldBe Array[Byte](1, 2, 3, 4)
  }

  test("out-of-precision decimal defaults fail during schema derivation") {
    val error = intercept[AvroTypeException](AvroSchema[TooLarge])
    error.getMessage should include("TooLarge.amount")
    error.getMessage should include("precision")
    error.getCause shouldBe a[AvroTypeException]
    AvroSchema[Omitted].getField("amount").hasDefaultValue shouldBe false
  }

  test("non-decimal fixed defaults retain their null-first union and read the original bytes") {
    given SchemaFor[Array[Byte]] = SchemaFor[Array[Byte]](Schema.createFixed("Four", null, "p", 4))
    val schema = AvroSchema[OptionalFixed]
    schema.getField("data").schema().getTypes.get(0).getType shouldBe Schema.Type.NULL
    read[OptionalFixed](schema).data.get shouldBe Array[Byte](1, 2, 3, 4)
  }

  test("an explicit converter takes precedence over decimal default validation") {
    val decimal = LogicalTypes.decimal(8, 2).addToSchema(Schema.create(Schema.Type.BYTES))
    given SchemaFor[BigDecimal] = SchemaFor[BigDecimal](decimal, _ => Array[Byte](42))
    AvroSchema[TooLarge].getField("amount").defaultVal() shouldBe Array[Byte](42)
  }
}
