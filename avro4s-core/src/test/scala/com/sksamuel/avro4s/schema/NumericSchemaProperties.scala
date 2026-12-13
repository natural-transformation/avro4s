package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalacheck.{Arbitrary, Gen, Properties}
import org.scalacheck.Prop.forAll

object NumericSchemaProperties extends Properties("Numeric field defaults") {
  import NumericSchemaTest.*

  private val longs = Gen.oneOf(Arbitrary.arbitrary[Int].map(_.toLong), Arbitrary.arbitrary[Long],
    Gen.oneOf(Int.MinValue.toLong - 1L, Int.MaxValue.toLong + 1L, Long.MaxValue, Long.MinValue))
  private val floats = Gen.oneOf(Arbitrary.arbitrary[Int].map(java.lang.Float.intBitsToFloat).suchThat(_.isFinite),
    Gen.oneOf(-0.0f, 0.0f, Float.MinPositiveValue, Float.MaxValue, Float.MinValue, 0.1f,
      Float.PositiveInfinity, Float.NegativeInfinity, Float.NaN))

  property("converted defaults compare equally after parsing and resolve to the original bits") =
    forAll(longs, floats) { (count, ratio) =>
      given SchemaFor[Long] = SchemaFor[Long](Schema.create(Schema.Type.LONG), _ => Long.box(count))
      given SchemaFor[Float] = SchemaFor[Float](Schema.create(Schema.Type.FLOAT), _ => Float.box(ratio))
      val schema = AvroSchema[Scalar]
      val parsed = new Schema.Parser().parse(schema.toString)
      def values(s: Schema): Boolean = {
        val record = readDefault(s)
        val f = record.get("ratio").asInstanceOf[Float]
        record.get("count") == Long.box(count) &&
          java.lang.Float.floatToRawIntBits(f) == java.lang.Float.floatToRawIntBits(ratio)
      }
      schema == parsed && parsed == schema && schema.toString == parsed.toString && values(schema) && values(parsed)
    }
}
