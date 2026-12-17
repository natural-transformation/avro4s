package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.avroutils.AvroSchemaMerge
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class AvroSchemaMergeTest extends AnyWordSpec with Matchers {
  "AvroSchemaMerge" should {
    "keep numeric defaults equal after export without modifying the source" in {
      val source = SchemaBuilder.record("Numbers").fields()
        .name("count").`type`().longType().longDefault(4L)
        .name("rate").`type`().floatType().floatDefault(123.458f)
        .endRecord()
      val before = source.toString
      val merged = AvroSchemaMerge("Result", "test", List(source))
      merged shouldBe new Schema.Parser().parse(merged.toString)
      merged.getField("count").defaultVal() shouldBe Long.box(4L)
      merged.getField("rate").defaultVal() shouldBe Float.box(123.458f)
      source.toString shouldBe before
    }

    "merge schemas with union type" in {
      val schemaOne = SchemaBuilder
        .builder("test")
        .record("s1")
        .fields()
        .requiredString("f1")
        .nullableLong("f2", 0)
        .endRecord()

      val schemaTwo = SchemaBuilder
        .builder("test")
        .record("s2")
        .fields()
        .optionalString("f1")
        .requiredLong("f2")
        .endRecord()

      val expected = SchemaBuilder
        .builder("test")
        .record("s3")
        .fields()
        .optionalString("f1")
        .nullableLong("f2", 0)
        .endRecord()

      AvroSchemaMerge.apply("s3", "test", List(schemaOne, schemaTwo)).toString shouldBe expected.toString
    }
  }
}
