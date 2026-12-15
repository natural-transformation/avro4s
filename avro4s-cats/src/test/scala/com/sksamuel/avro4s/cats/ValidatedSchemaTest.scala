package com.sksamuel.avro4s.cats

import _root_.cats.data.Validated
import com.sksamuel.avro4s.*
import org.apache.avro.generic.{GenericData, GenericRecord}
import org.apache.avro.{LogicalTypes, Schema}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer

class ValidatedSchemaTest extends AnyFunSuite with Matchers {
  private type Result = Validated[BigDecimal, BigDecimal]
  private val derived = AvroSchema[Result]

  private def wrapper(index: Int, scale: Int): Schema = {
    val original = derived.getTypes.get(index)
    val payload = LogicalTypes.decimal(8, scale).addToSchema(Schema.create(Schema.Type.BYTES))
    Schema.createRecord(original.getName, null, original.getNamespace, false,
      java.util.List.of(new Schema.Field("value", payload)))
  }

  private val invalid = wrapper(0, 3)
  private val valid = wrapper(1, 4)
  private val supplied = Schema.createUnion(valid, invalid)
  private val cases = List[(Result, Schema, Int)](
    (Validated.Valid(BigDecimal("12.3456")), valid, 123456),
    (Validated.Invalid(BigDecimal("-12.345")), invalid, -12345))

  test("writes each side using its named wrapper and its supplied decimal scale") {
    val encode = Encoder[Result].encode(supplied)
    for ((value, branch, unscaled) <- cases) {
      val record = encode(value).asInstanceOf[GenericRecord]
      record.getSchema shouldBe branch
      record.get("value") shouldBe ByteBuffer.wrap(BigInt(unscaled).toByteArray)
    }
  }

  test("reads independent records with the scale of each wrapper, even with a different prepared schema") {
    for (schema <- List(supplied, derived)) {
      val decode = Decoder[Result].decode(schema)
      for ((value, branch, unscaled) <- cases) {
        val record = new GenericData.Record(branch)
        record.put("value", ByteBuffer.wrap(BigInt(unscaled).toByteArray))
        decode(record) shouldBe value
      }
    }
  }

  test("a mapped wrapper retains its value field through schema JSON") {
    val mapped = new Schema.Parser().parse(SchemaFor[Result](supplied).withFieldMapper(PascalCase).schema.toString)
    val encode = Encoder[Result].encode(mapped)
    val decode = Decoder[Result].decode(mapped)
    for ((value, _, unscaled) <- cases) {
      val record = encode(value).asInstanceOf[GenericRecord]
      record.get("Value") shouldBe ByteBuffer.wrap(BigInt(unscaled).toByteArray)
      decode(record) shouldBe value
    }
  }

  test("rejects ambiguous wrapper names before writing a value on the wrong side") {
    val other = Schema.createRecord("ValidWrapper__Other", null, "example", false, java.util.List.of[Schema.Field]())
    intercept[Avro4sConfigurationException](Encoder[Result].encode(Schema.createUnion(valid, other)))
  }
}
