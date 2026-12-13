package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.OptionDecoder
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object TransientTypeTest {
  // The accessor returns Option on the JVM, but the constructor needs a boxed Label.
  case class Label(value: Option[String]) extends AnyVal
  case class Tagged(written: Int, @AvroTransient local: Label = Label(None))
  case class WithDefault(written: Int, @AvroTransient(useDefault = true) local: Label = Label(None))
  case class Envelope(inner: Tagged = Tagged(-1, Label(Some("fallback"))), tail: String)
  given Decoder[Label] = Decoder[Option[String]].map(Label.apply)
  given SchemaFor[Label] = SchemaFor[Option[String]].forType[Label]

  case class ScalarUnion(written: Int, @AvroTransient local: String | Int)
  case class Cat(id: Int)
  case class Dog(name: String)
  case class RecordUnion(written: Int, @AvroTransient local: Cat | Dog)
  case class NullableUnion(written: Int, @AvroTransient local: String | None.type)

  trait Env {
    type Secret
    case class Entry(written: Int, @AvroTransient local: Secret)
  }
  object TextEnv extends Env { type Secret = String }
  type Pick[A] = A match {
    case Int => String
    case String => Int
  }
  case class Matched[A](written: Int, @AvroTransient local: Pick[A])
  class Outer[A] {
    case class Nested(written: Int, @AvroTransient local: A)
  }

  // Every flat model above has the same one-field wire layout. None of the
  // omitted fields needs a schema or a prepared decoder.
  val schema: Schema = SchemaBuilder.record("Written").fields().requiredInt("written").endRecord()
  def unused[A]: Decoder[A] = new Decoder[A] {
    def decode(schema: Schema) = throw new AssertionError("transient decoder prepared")
  }
  given scalarDecoder: Decoder[String | Int] = unused
  given recordDecoder: Decoder[Cat | Dog] = unused
  given nullableDecoder: Decoder[String | None.type] = unused
}

class TransientTypeTest extends AnyFunSuite with Matchers {
  import DirectDecodeSupport.*
  import TransientFieldTest.Generic
  import TransientTypeTest.{given, *}

  private val bytes = rawBytes(_.writeInt(7))

  private def rejects[T: Decoder](target: Schema = schema, input: Array[Byte] = bytes): Unit =
    for (decoder <- List(Decoder[T], Decoder[T].strict)) {
      val first = intercept[Avro4sDecodingException](generic(decoder, target, input))
      val second = intercept[Avro4sDecodingException](direct(decoder, target, input))
      first.value shouldBe "local"
      first.getMessage should include("useDefault = true")
      second.getMessage shouldBe first.getMessage
    }

  test("a value class wrapping an Option cannot cause the enclosing default to replace a written record") {
    rejects[Tagged]()
    val input = rawBytes { out =>
      out.writeInt(7)
      out.writeString("tail")
    }
    rejects[Envelope](AvroSchema[Envelope], input)
  }

  test("an explicit boxed value-class default is valid and retains the written value") {
    val reader = Decoder.derived[WithDefault]
    generic(reader, schema, bytes) shouldBe WithDefault(7, Label(None))
    direct(reader, schema, bytes) shouldBe WithDefault(7, Label(None))
  }

  test("a union erased to Object or Serializable cannot receive None unless it is a member") {
    rejects[ScalarUnion]()
    rejects[RecordUnion]()
    val reader = Decoder[NullableUnion]
    generic(reader, schema, bytes) shouldBe NullableUnion(7, None)
    direct(reader, schema, bytes) shouldBe NullableUnion(7, None)
  }

  test("a path-dependent type or match type resolved to String cannot receive None") {
    rejects[TextEnv.Entry]()
    rejects[Matched[Int]]()
  }

  test("an erased transient never evaluates its lazy decoder") {
    given Decoder[String] = throw new AssertionError("transient decoder evaluated")
    rejects[Generic[String]]()
  }

  test("an outer type argument can accept None with a custom or wrapped option decoder") {
    val outer = new Outer[Option[String]]
    def check(using Decoder[Option[String]]): Unit = {
      val reader = Decoder[outer.Nested]
      generic(reader, schema, bytes) shouldBe outer.Nested(7, None)
      direct(reader, schema, bytes) shouldBe outer.Nested(7, None)
    }
    check(using unused[Option[String]])
    check(using new OptionDecoder[String](Decoder[String]).strict)
  }

  test("a generic field of type None.type accepts None while Some[String] rejects it") {
    given Decoder[None.type] = unused
    given Decoder[Some[String]] = unused
    val reader = Decoder[Generic[None.type]]
    generic(reader, schema, bytes) shouldBe Generic[None.type](7, None)
    direct(reader, schema, bytes) shouldBe Generic[None.type](7, None)
    rejects[Generic[Some[String]]]()
  }

  test("an abstract parameter uses its option decoder without relying on the JVM accessor") {
    def polymorphic[A: Decoder]: Decoder[Generic[A]] = Decoder.derived[Generic[A]]
    val reader = polymorphic[Option[String]](using Decoder[Option[String]].strict)
    generic(reader, schema, bytes) shouldBe Generic(7, None)
    direct(reader, schema, bytes) shouldBe Generic(7, None)
    rejects[Generic[String]]()(using polymorphic[String])
  }

  test("manually constructed record decoders recognize strict and prepared options") {
    def check(using Decoder[Option[String]]): Unit = {
      val ctx = magnolia1.CaseClassDerivation.fromMirror[Decoder, Generic[Option[String]]](
        summon[scala.deriving.Mirror.ProductOf[Generic[Option[String]]]])
      val reader = new com.sksamuel.avro4s.decoders.RecordDecoder(ctx)
      generic(reader, schema, bytes) shouldBe Generic(7, None)
      direct(reader, schema, bytes) shouldBe Generic(7, None)
    }
    val option = Decoder[Option[String]]
    check(using option.strict)
    check(using new PreparedDecoder(option, AvroSchema[Option[String]]))
  }
}
