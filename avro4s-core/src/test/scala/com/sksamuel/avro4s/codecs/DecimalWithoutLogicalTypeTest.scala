package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroOutputStream, Encoder, ToRecord}
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite

import java.io.ByteArrayOutputStream

/**
  * A BYTES or FIXED schema can lack the decimal logical type: it was left out, or Avro's parser
  * dropped an invalid one. A decimal encoder for it must still prepare and fail at the
  * first decimal, so that records without a decimal value can be written.
  */
object DecimalWithoutLogicalTypeTest {

  final case class Payment(id: String, amount: Option[BigDecimal])
  val paymentEncoder: Encoder[Payment] = Encoder[Payment]
  val paymentToRecord: Schema => ToRecord[Payment] = schema => ToRecord[Payment](schema)(using paymentEncoder)

  def paymentSchema(decimal: Schema): Schema = SchemaBuilder.record("Payment").fields()
    .requiredString("id")
    .name("amount").`type`(Schema.createUnion(Schema.create(Schema.Type.NULL), decimal)).noDefault()
    .endRecord()
}

class DecimalWithoutLogicalTypeTest extends AnyFunSuite with StreamParity {

  import DecimalWithoutLogicalTypeTest.*

  private val bytes = SchemaBuilder.builder.bytesType
  private val fixed = SchemaBuilder.fixed("Amount").size(8)
  // Avro drops a logical type whose scale is above its precision.
  private val invalid = new Schema.Parser().parse("""{"type": "bytes", "logicalType": "decimal", "precision": 4, "scale": 8}""")
  private val schemas = Seq(bytes, fixed, invalid)

  test("the schemas have no logical type") {
    schemas.foreach(_.getLogicalType shouldBe null)
  }

  test("the generic path prepares, and fails at the first decimal") {
    schemas.foreach { schema =>
      val encode = Encoder[BigDecimal].encode(schema)
      intercept[NullPointerException](encode(BigDecimal("1.5")))
    }
  }

  test("a record without a decimal value encodes") {
    schemas.foreach { schema =>
      val record = paymentToRecord(paymentSchema(schema)).to(Payment("a", None))
      record.get("amount") shouldBe null
    }
  }

  test("a binary stream writes records until the first decimal, which fails and writes nothing") {
    schemas.foreach { schema =>
      streamsLikeGenericPath(paymentEncoder, paymentSchema(schema))(
        Payment("a", None), Payment("b", Some(BigDecimal("1.5"))), Payment("c", None))
      byStream(paymentEncoder, paymentSchema(schema))(Payment("a", None)).bytes shouldBe Seq[Byte](2, 97, 0)
    }
  }

  test("empty collections and the other side of an Either") {
    schemas.foreach { schema =>
      streamsLikeGenericPath(Encoder[Seq[BigDecimal]], Schema.createArray(schema))(Nil, Seq(BigDecimal(1)), Nil)
      streamsLikeGenericPath(Encoder[Map[String, BigDecimal]], Schema.createMap(schema))(Map.empty, Map("a" -> BigDecimal(1)))
      streamsLikeGenericPath(Encoder[Either[Boolean, BigDecimal]], Schema.createUnion(Schema.create(Schema.Type.BOOLEAN), schema))(
        Left(true), Right(BigDecimal(1)), Left(false))
    }
  }

  test("data and JSON streams are built") {
    schemas.foreach { schema =>
      AvroOutputStream.data[Payment](paymentSchema(schema), paymentEncoder).to(new ByteArrayOutputStream()).build().close()
      AvroOutputStream.json[Payment](paymentSchema(schema), paymentEncoder).to(new ByteArrayOutputStream()).build().close()
    }
  }
}
