package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.{AvroSchema, Decoder, FieldMapper, PascalCase, SchemaFor, SnakeCase}
import org.apache.avro.{Schema, SchemaNormalization}
import org.apache.avro.generic.GenericData
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

class FieldMapperFieldTest extends AnyWordSpec with Matchers {

  "fieldMapper" should {
    "use a mapped reader when the writer lost original names in canonical form" in {
      val reader = SchemaFor[MappedPerson].withFieldMapper(SnakeCase).schema
      val writer = new Schema.Parser().parse(SchemaNormalization.toParsingForm(reader))
      val row = new GenericData.Record(writer)
      row.put("first_name", "Ada")
      row.put("birth_year", 1815)
      Decoder[MappedPerson].decode(reader)(row) shouldBe MappedPerson("Ada", 1815)
    }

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
case class MappedPerson(firstName: String = "unknown", birthYear: Int = 0)
