package com.sksamuel.client

import com.sksamuel.avro4s.{Encoder, SchemaFor}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import scala.util.Using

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

  test("schema-only type changes do not need to choose between encoders") {
    case class Label(value: String)
    given first: Encoder[Label] = Encoder[String].contramap(_.value)
    given second: Encoder[Label] = Encoder[String].contramap(_.value.toUpperCase)
    val raw = SchemaFor[String]
    raw.forType[Label].schema shouldBe raw.schema
    raw.map[Label](identity).schema shouldBe raw.schema
  }

  test("serialized schemas do not capture the job that provides an encoder") {
    case class Age(years: Short)
    class Job {
      given Encoder[Age] = Encoder[Short].contramap(_.years)
      val plain = SchemaFor[Short].forType[Age]
      val explicit = plain.withEncoderDefaults
    }
    val job = new Job
    for (schema <- List(job.plain, job.explicit)) {
      val bytes = new ByteArrayOutputStream()
      Using.resource(new ObjectOutputStream(bytes))(_.writeObject(schema))
      val copy = Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray))) {
        _.readObject().asInstanceOf[SchemaFor[Age]]
      }
      copy.schema shouldBe SchemaFor[Short].schema
    }
  }
}
