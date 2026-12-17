package com.sksamuel.avro4s.record.decoder

import com.sksamuel.avro4s.*
import org.apache.avro.{LogicalTypes, Schema}
import org.apache.avro.generic.GenericData
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer

object CustomDecimalUnionTest {
  case class Money(amount: BigDecimal)
  case class Bill(amount: Money = Money(0))
  case class Price(amount: BigDecimal = 0)
}

class CustomDecimalUnionTest extends AnyFunSuite with Matchers {
  import CustomDecimalUnionTest.*

  private def decimal(scale: Int): Schema =
    LogicalTypes.decimal(8, scale).addToSchema(Schema.create(Schema.Type.BYTES))

  private def bill(amount: Schema): Schema =
    Schema.createRecord("Bill", null, null, false, java.util.List.of(new Schema.Field("amount", amount)))

  private val reader = bill(decimal(2))
  private val writer = bill(Schema.createUnion(AvroSchema[None.type], AvroSchema[String], decimal(4)))

  private def row(value: Any, schema: Schema = writer): GenericData.Record = {
    val record = new GenericData.Record(schema)
    record.put("amount", value)
    record
  }

  // This decoder needs a decimal schema to prepare, even for older representations.
  private def money(onlyCents: Boolean = false): Decoder[Money] = new Decoder[Money] {
    def decode(schema: Schema): Any => Money = {
      val scale = schema.getLogicalType.asInstanceOf[LogicalTypes.Decimal].getScale
      if (onlyCents && scale != 2) throw new Avro4sConfigurationException("Expected cents")
      value => value match {
        case cents: Long => Money(BigDecimal(cents, scale))
        case old: GenericData.Record => Money(BigDecimal(old.get("cents").asInstanceOf[Long], scale))
        case text: CharSequence => Money(BigDecimal(text.toString))
        case bytes: ByteBuffer => Money(BigDecimal(BigInt(bytes.array()), scale))
        case converted: java.math.BigDecimal => Money(BigDecimal(converted))
        case null => Money(-1)
      }
    }
  }

  test("BigDecimals.AsString distinguishes numeric text from scaled bytes and fixed values") {
    given SchemaFor[BigDecimal] = BigDecimals.AsString
    val prepared = AvroSchema[Price]
    val text = AvroSchema[String]
    val fixed = LogicalTypes.decimal(8, 3).addToSchema(Schema.createFixed("Cash", null, "shop", 4))
    val plain = Schema.createFixed("Text", null, "shop", 2)
    val scaledBytes = bill(Schema.createUnion(text, decimal(2)))
    val scaledFixed = bill(Schema.createUnion(fixed, text, Schema.create(Schema.Type.BYTES), plain))
    // The UTF-8 bytes for "11" are also the unscaled integer 12593.
    val digits = Array[Byte](0x31, 0x31)
    val scaled = new GenericData.Fixed(fixed, Array[Byte](0, 0) ++ digits)
    for (policy <- DecodingPolicy.values) {
      val read = Decoder[Price].withPolicy(policy).decode(prepared)
      read(row(new Utf8("11"), scaledBytes)) shouldBe Price(11)
      read(row(ByteBuffer.wrap(digits), scaledBytes)) shouldBe Price(BigDecimal("125.93"))
      read(row(scaled, scaledFixed)) shouldBe Price(BigDecimal("12.593"))
      read(row(ByteBuffer.wrap(digits), scaledFixed)) shouldBe Price(11)
      read(row(new GenericData.Fixed(plain, digits), scaledFixed)) shouldBe Price(11)
      read(row("-3.25", scaledFixed)) shouldBe Price(BigDecimal("-3.25"))
    }
  }

  test("a plain long keeps the reader scale whether or not the union also contains text") {
    given Decoder[Money] = money()
    val cents = AvroSchema[Long]
    val binary = decimal(4)
    val plain = bill(Schema.createUnion(cents, binary))
    val mixed = bill(Schema.createUnion(cents, AvroSchema[String], binary))
    for (policy <- DecodingPolicy.values) {
      val read = Decoder[Bill].withPolicy(policy).decode(reader)
      for (schema <- List(plain, mixed)) {
        read(row(125L, schema)) shouldBe Bill(Money(BigDecimal("1.25")))
        read(row(ByteBuffer.wrap(Array[Byte](125)), schema)) shouldBe Bill(Money(BigDecimal("0.0125")))
      }
      read(row(new Utf8("2.50"), mixed)) shouldBe Bill(Money(BigDecimal("2.50")))
    }
  }

  test("a custom decoder can still read a legacy record beside text and decimal bytes") {
    given Decoder[Money] = money()
    val legacy = Schema.createRecord("LegacyPrice", null, "shop", false,
      java.util.List.of(new Schema.Field("cents", AvroSchema[Long])))
    val price = new GenericData.Record(legacy)
    price.put("cents", 725L)
    val mixed = bill(Schema.createUnion(AvroSchema[String], decimal(4), legacy))
    Decoder[Bill].strict.decode(reader)(row(price, mixed)) shouldBe Bill(Money(BigDecimal("7.25")))
  }

  test("a timestamp cannot be interpreted as cents even by a decoder that accepts long values") {
    given Decoder[Money] = money()
    val timestamp = LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG))
    for (union <- List(Schema.createUnion(timestamp, decimal(4)),
                       Schema.createUnion(timestamp, AvroSchema[String], decimal(4)))) {
      val schema = bill(union)
      val written = row(125L, schema)
      Decoder[Bill].decode(reader)(written) shouldBe Bill()
      for (policy <- List(DecodingPolicy.Strict, DecodingPolicy.RejectConfigurationErrors)) {
        val read = Decoder[Bill].withPolicy(policy).decode(reader)
        val error = intercept[Avro4sConfigurationException](read(written))
        error.getCause shouldBe a[ClassCastException]
        read(row(ByteBuffer.wrap(Array[Byte](125)), schema)) shouldBe Bill(Money(BigDecimal("0.0125")))
      }
    }
  }

  test("valid text never becomes the Scala default and binary values retain the writer scale") {
    given Decoder[Money] = money()
    for (policy <- DecodingPolicy.values) {
      val read = Decoder[Bill].withPolicy(policy).decode(reader)
      read(row(new Utf8("1.25"))) shouldBe Bill(Money(BigDecimal("1.25")))
      read(row(ByteBuffer.wrap(Array[Byte](125)))) shouldBe Bill(Money(BigDecimal("0.0125")))
      read(row("2.50")) shouldBe Bill(Money(BigDecimal("2.50")))
    }
  }

  test("the custom decoder receives converted decimal values and explicit nulls") {
    given Decoder[Money] = money()
    val read = Decoder[Bill].strict.decode(reader)
    read(row(new java.math.BigDecimal("7.89"))) shouldBe Bill(Money(BigDecimal("7.89")))
    read(row(null)) shouldBe Bill(Money(-1))
  }

  test("a plain text fallback preserves explicit configuration failures under checked policies") {
    given Decoder[Money] = new Decoder.Delegating[Money](money()) {
      override def decode(schema: Schema): Any => Money = {
        if (schema.getType == Schema.Type.STRING) throw new Avro4sConfigurationException("Text disabled")
        super.decode(schema)
      }
    }
    for (policy <- List(DecodingPolicy.Strict, DecodingPolicy.RejectConfigurationErrors)) {
      val read = Decoder[Bill].withPolicy(policy).decode(reader)
      read(row(ByteBuffer.wrap(Array[Byte](125)))) shouldBe Bill(Money(BigDecimal("0.0125")))
      intercept[Avro4sConfigurationException](read(row("1.25"))).getMessage should include("Text disabled")
    }
  }

  test("an unsupported writer scale fails only for the binary branch and cannot fall back to cents") {
    given Decoder[Money] = money(onlyCents = true)
    for (policy <- List(DecodingPolicy.Strict, DecodingPolicy.RejectConfigurationErrors)) {
      val read = Decoder[Bill].withPolicy(policy).decode(reader)
      read(row("1.25")) shouldBe Bill(Money(BigDecimal("1.25")))
      val error = intercept[Avro4sConfigurationException](read(row(ByteBuffer.wrap(Array[Byte](125)))))
      error.getMessage should include("Expected cents")
    }
  }
}
