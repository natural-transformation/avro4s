package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericDatumReader}
import org.apache.avro.io.DecoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.time.Instant

object NumericSchemaTest {
  case class Scalar(id: Int, count: Long = 1L, ratio: Float = 123.458f)
  case class Nested(id: Int, counts: List[Long] = List(Int.MinValue.toLong, 0L, Int.MaxValue.toLong, Long.MaxValue),
                    ratios: Map[String, List[Float]] = Map("x" -> List(-0.0f, Float.MinPositiveValue, Float.MaxValue)),
                    at: Instant = Instant.ofEpochMilli(3), row: Scalar = Scalar(2),
                    amount: Option[Long] = Some(5L), ratio: Either[String, Float] = Right(0.5f))

  def readDefault(schema: Schema): GenericData.Record = {
    val writer = SchemaBuilder.record(schema.getFullName).fields().requiredInt("id").endRecord()
    val in = DecoderFactory.get().binaryDecoder(Array[Byte](2), null)
    new GenericDatumReader[GenericData.Record](writer, schema, new GenericData()).read(null, in)
  }
}

class NumericSchemaTest extends AnyFunSuite with Matchers {
  import NumericSchemaTest.*

  test("small long and finite float defaults equal their JSON representation without losing their Avro types") {
    val schema = AvroSchema[Scalar]
    val parsed = new Schema.Parser().parse(schema.toString)
    schema.getField("count").defaultVal() shouldBe a [java.lang.Long]
    schema.getField("ratio").defaultVal() shouldBe a [java.lang.Float]
    schema.getField("count") shouldBe parsed.getField("count")
    schema.getField("ratio") shouldBe parsed.getField("ratio")
    schema shouldBe parsed
    schema.hashCode() shouldBe parsed.hashCode()
    schema.toString shouldBe parsed.toString
    Decoder[Scalar].strict.decode(schema)(readDefault(schema)) shouldBe Scalar(1)
  }

  test("nested numbers, timestamps and union defaults retain their JSON, branch order and missing-field values") {
    val schema = AvroSchema[Nested]
    val parsed = new Schema.Parser().parse(schema.toString)
    schema shouldBe parsed
    schema.toString shouldBe parsed.toString
    schema.getField("amount").schema().getTypes.get(0).getType shouldBe Schema.Type.LONG
    schema.getField("ratio").schema().getTypes.get(0).getType shouldBe Schema.Type.STRING
    for (reader <- List(schema, parsed)) {
      val row = readDefault(reader)
      row.get("at") shouldBe Long.box(3)
      row.get("ratio") shouldBe Float.box(0.5f)
      val decoded = Decoder[Nested].strict.decode(reader)(row)
      decoded.ratios shouldBe Nested(1).ratios
      decoded.counts shouldBe Nested(1).counts
      decoded.row shouldBe Scalar(2)
      decoded.amount shouldBe Some(5L)
    }
  }
}
