package com.sksamuel.client

import com.sksamuel.avro4s.{Encoder, SchemaFor}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

// Exercise the inline API outside the library's private[avro4s] scope.
class SchemaForClientTest extends AnyFunSuite with Matchers {
  test("mapping a schema does not require the target type to have an encoder") {
    final class Opaque
    case class Model(field: Opaque)
    val raw = SchemaFor[String]
    raw.forType[Model].schema shouldBe raw.schema
    raw.map[Model](identity).schema shouldBe raw.schema
  }

  test("schema-only clients do not initialize encoders") {
    final class Label
    given Encoder[Label] = throw new IllegalStateException("initialized unused encoder")
    val schema = SchemaFor[String].forType[Label]
    schema.map[Label](identity).schema shouldBe SchemaFor[String].schema
  }
}
