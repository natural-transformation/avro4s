package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.rawBytes
import com.sksamuel.avro4s.codecs.UnionCodecSafetyTest.roundTrip
import org.apache.avro.{LogicalTypes, Schema}
import org.apache.avro.io.DecoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object DecimalSerializationTest {
  case class Payment(price: BigDecimal)
}

class DecimalSerializationTest extends AnyFunSuite with Matchers {
  import DecimalSerializationTest.*

  test("prepared record functions and direct codecs rebuild byte and fixed decimals after serialization") {
    for (storage <- List(Schema.create(Schema.Type.BYTES), Schema.createFixed("Amount", null, "test", 16))) {
      val decimal = LogicalTypes.decimal(32, 4).addToSchema(storage)
      val schema = Schema.createRecord("Payment", null, "test", false, java.util.List.of(new Schema.Field("price", decimal)))
      val encode = roundTrip(Encoder[Payment].encode(schema))
      val decode = roundTrip(Decoder[Payment].decode(schema))
      val write = roundTrip(Encoder[Payment].directWriter(schema))
      val read = roundTrip(Decoder[Payment].directReader(schema))
      for (value <- List(Payment(BigDecimal("-1.2500")), Payment(BigDecimal("123456789012345678901.2345")))) {
        decode(encode(value)) shouldBe value
        val bytes = rawBytes(write.write(value, _))
        bytes shouldBe DirectDecodeSupport.write(Encoder[Payment], schema, value)
        read.read(DecoderFactory.get().binaryDecoder(bytes, null)) shouldBe value
      }
    }
  }
}
