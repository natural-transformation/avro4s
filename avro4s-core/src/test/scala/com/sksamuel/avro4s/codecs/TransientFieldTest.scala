package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object TransientFieldTest {
  case class Inner(written: Int, @AvroTransient local: String = "fresh")
  case class Outer(inner: Inner = Inner(-1), tail: String)
  case class Missing(@AvroTransient(useDefault = true) local: Int, written: Int)
  case class WithMissing(inner: Missing = Missing(0, -1), tail: String)
  case class Optional(written: Int, @AvroTransient local: Option[String] = Some("ignored"))
  case class Fixed(written: Int, @AvroTransient(useDefault = true) local: String = "fresh")
  case class Valid(inner: Fixed = Fixed(-1), tail: String)
  case class Generic[A](written: Int, @AvroTransient local: A)
}

class TransientFieldTest extends AnyFunSuite with Matchers {
  import DirectDecodeSupport.*
  import TransientFieldTest.*

  private def checkError[T: Decoder: SchemaFor](message: String): Unit = {
    val schema = AvroSchema[T]
    val bytes = rawBytes { out =>
      out.writeInt(5)
      out.writeString("tail")
    }
    for (decoder <- List(Decoder[T], Decoder[T].strict)) {
      val first = intercept[Avro4sDecodingException](generic(decoder, schema, bytes))
      val second = intercept[Avro4sDecodingException](direct(decoder, schema, bytes))
      first.value shouldBe "local"
      first.getMessage should include(message)
      second.getMessage shouldBe first.getMessage
    }
  }

  test("a non-optional transient cannot cause an enclosing default to replace a written record") {
    checkError[Outer]("@AvroTransient(useDefault = true)")
  }

  test("a requested but missing transient default also fails through an enclosing default") {
    checkError[WithMissing]("to define a default value")
  }

  test("mapping an Option decoder to a non-Option cannot make a transient accept None") {
    given Decoder[String] = Decoder[Option[Int]].map(_.toString)
    val schema = AvroSchema[Inner]
    val bytes = rawBytes(_.writeInt(9))
    val decoder = Decoder[Inner]
    intercept[Avro4sDecodingException](generic(decoder, schema, bytes))
    intercept[Avro4sDecodingException](direct(decoder, schema, bytes))
  }

  test("a custom Option decoder is never prepared for a transient field") {
    given Decoder[Option[String]] = new Decoder[Option[String]] {
      def decode(schema: Schema) = throw new AssertionError("transient decoder prepared")
    }
    val schema = AvroSchema[Optional]
    val decoder = Decoder[Optional]
    val bytes = rawBytes(_.writeInt(7))
    generic(decoder, schema, bytes) shouldBe Optional(7, None)
    direct(decoder, schema, bytes) shouldBe Optional(7, None)
    val erased = Decoder[Generic[Option[String]]]
    generic(erased, schema, bytes) shouldBe Generic(7, None)
    direct(erased, schema, bytes) shouldBe Generic(7, None)
  }

  test("erased parameters distinguish an Option from a required field") {
    val bytes = rawBytes(_.writeInt(7))
    val schema = AvroSchema[Generic[String]]
    val required = Decoder[Generic[String]]
    val optional = Decoder[Generic[Option[String]]]
    intercept[Avro4sDecodingException](generic(required, schema, bytes))
    intercept[Avro4sDecodingException](direct(required, schema, bytes))
    generic(optional, schema, bytes) shouldBe Generic(7, None)
    direct(optional, schema, bytes) shouldBe Generic(7, None)
  }
}
