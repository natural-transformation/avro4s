package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.{AvroSchema, FieldMapper, PascalCase, SchemaFor, SnakeCase}
import org.apache.avro.SchemaNormalization
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class FieldMapperFieldTest extends AnyWordSpec with Matchers {

  "fieldMapper" should {
    "defaultNoChange" in {
      val expected = new org.apache.avro.Schema.Parser().parse(getClass.getResourceAsStream("/field_mapper_default.json"))
      val schema = SchemaFor[NamingStrategyTest].schema
      schema.toString(true) shouldBe expected.toString(true)
    }
    "support pascal case" in {
      val expected = new org.apache.avro.Schema.Parser().parse(getClass.getResourceAsStream("/field_mapper_pascal.json"))
      val schema = SchemaFor[NamingStrategyTest].withFieldMapper(PascalCase).schema
      SchemaNormalization.toParsingForm(schema) shouldBe SchemaNormalization.toParsingForm(expected)
      expected.getField("CamelCase").addProp("avro4s.originalName", "camelCase")
      expected.getField("Lower").addProp("avro4s.originalName", "lower")
      expected.getField("MultipleWordsInThis").addProp("avro4s.originalName", "multipleWordsInThis")
      expected.getField("Nested").addProp("avro4s.originalName", "nested")
      expected.getField("Nested").schema().getField("CamelCase").addProp("avro4s.originalName", "camelCase")
      schema.toString(true) shouldBe expected.toString(true)
    }
    "support snake case" in {
      val expected = new org.apache.avro.Schema.Parser().parse(getClass.getResourceAsStream("/field_mapper_snake.json"))
      val schema = SchemaFor[NamingStrategyTest].withFieldMapper(SnakeCase).schema
      SchemaNormalization.toParsingForm(schema) shouldBe SchemaNormalization.toParsingForm(expected)
      expected.getField("camel_case").addProp("avro4s.originalName", "camelCase")
      expected.getField("multiple_words_in_this").addProp("avro4s.originalName", "multipleWordsInThis")
      expected.getField("starts_with_upper").addProp("avro4s.originalName", "StartsWithUpper")
      expected.getField("nested").schema().getField("camel_case").addProp("avro4s.originalName", "camelCase")
      schema.toString(true) shouldBe expected.toString(true)
    }
  }
}

case class NamingStrategyTest(camelCase: String, lower: String, multipleWordsInThis: String, StartsWithUpper: String, nested: NamingStrategy2)
case class NamingStrategy2(camelCase: String)
