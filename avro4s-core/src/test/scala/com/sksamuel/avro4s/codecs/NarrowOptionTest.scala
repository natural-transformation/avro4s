package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes, write}
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import scala.util.Using

class NarrowOptionTest extends AnyFunSuite with Matchers {
  import NarrowOptionProperties.{Defaults, Reading}

  private def restored[A](value: A): A = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray)))(_.readObject().asInstanceOf[A])
  }

  test("a restored option encoder, generic function and direct writer keep the int branch") {
    def check[T: SchemaFor: Encoder](value: T, expected: Int): Unit = {
      val schema = AvroSchema[Option[T]]
      val encoder = restored(Encoder[Option[T]])
      val bytes = rawBytes { out =>
        out.writeIndex(1)
        out.writeInt(expected)
      }
      restored(encoder.encode(schema))(Some(value)).getClass shouldBe classOf[java.lang.Integer]
      write(encoder, schema, Some(value)) shouldBe bytes
      val writer = restored(encoder.directWriter(schema))
      rawBytes(writer.write(Some(value), _)) shouldBe bytes
      rawBytes(writer.write(None, _)) shouldBe Array[Byte](0)
    }
    check(Byte.MinValue, -128)
    check(Short.MaxValue, 32767)
  }

  test("an option with an int-first default keeps the null tag and reads older records") {
    val schema = new Schema.Parser().parse(AvroSchema[Defaults].toString)
    val encoder = Encoder[Defaults]
    val decoder = Decoder[Defaults].strict
    val absent = Defaults(None, None)
    val bytes = Array[Byte](2, 2)
    rawBytes(encoder.directWriter(schema).write(absent, _)) shouldBe bytes
    direct(decoder, schema, bytes) shouldBe absent
    generic(decoder, schema, bytes) shouldBe absent
    val old = Schema.createRecord(schema.getName, null, schema.getNamespace, false)
    old.setFields(java.util.List.of(new Schema.Field("id", Schema.create(Schema.Type.INT))))
    val stream = AvroInputStream.binary[Defaults](using decoder).from(Array[Byte](2)).build(old, schema)
    Using.resource(stream)(_.iterator.toList) shouldBe List(Defaults())
  }

  test("null-first fields keep the 5.3.0 null bytes and encode signed limits as Avro ints") {
    val schema = AvroSchema[Reading]
    val encoder = Encoder[Reading]
    val writer = encoder.directWriter(schema)
    val decoder = Decoder[Reading].strict
    // The released 5.3.0 reader accepts these bytes, including the signed
    // limits that its writer could not encode inside an Option.
    val cases = List(
      Reading(None, None) -> "0000",
      Reading(None, Some(-1)) -> "000201",
      Reading(Some(Byte.MinValue), Some(Short.MaxValue)) -> "02ff0102feff03",
      Reading(Some(Byte.MaxValue), Some(Short.MinValue)) -> "02fe0102ffff03")
    cases.foreach { (value, hex) =>
      val bytes = java.util.HexFormat.of().parseHex(hex)
      write(encoder, schema, value) shouldBe bytes
      rawBytes(writer.write(value, _)) shouldBe bytes
      direct(decoder, schema, bytes) shouldBe value
    }
  }
}
