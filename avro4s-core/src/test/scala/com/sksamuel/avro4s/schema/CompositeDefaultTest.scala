package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.time.LocalDate

object CompositeDefaultTest {
  case class Small(id: Int, b: Byte = -1, n: Short = 32767, date: LocalDate = LocalDate.ofEpochDay(-2))
  case class Item(name: String, n: Short, day: Option[LocalDate])
  val item = Item("old", 123, Some(LocalDate.ofEpochDay(7)))
  case class Basket(id: Int, items: List[Item] = List(item, item.copy(day = None)),
                    lookup: Map[String, Item] = Map("id" -> item),
                    nested: List[List[Short]] = List(List(2, 1), Nil))
  case class Choice(id: Int, text: Either[String, Int] = Left("ok"), count: Either[String, Int] = Right(3))
  case class Bytes(id: Int, data: List[Byte] = List(-1, 0, 3))

  // Keep the derivations next to the default expressions. This also lets
  // incremental compilation reuse them without expanding macros from TASTy.
  given SchemaFor[Basket] = SchemaFor.derived[Basket]
  given Decoder[Basket] = Decoder.derived[Basket]
}

class CompositeDefaultTest extends AnyFunSuite with Matchers {
  import CompositeDefaultTest.{given, *}

  private def check[T: SchemaFor: Decoder](expected: T): Unit = {
    val reader = new Schema.Parser().parse(AvroSchema[T].toString)
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val stream = AvroInputStream.binary[T].from(Array[Byte](2)).build(writer, reader)
    try stream.iterator.next() shouldBe expected finally stream.close()
  }

  test("reader defaults for narrow integers and dates use Avro int values") {
    check(Small(1))
  }

  test("record and collection defaults are converted recursively") {
    check(Basket(1))
  }

  test("Either defaults preserve branch order and both sides still round trip") {
    check(Choice(1))
    val schema = AvroSchema[Choice]
    val out = new java.io.ByteArrayOutputStream()
    val stream = AvroOutputStream.binary(schema, Encoder[Choice]).to(out).build()
    val values = List(Choice(2), Choice(3, Right(4), Left("later")))
    try stream.write(values) finally stream.close()
    val input = AvroInputStream.binary[Choice].from(out.toByteArray).build(schema, schema)
    try input.iterator.toList shouldBe values finally input.close()
  }

  test("byte collections use the bytes schema, including negative bytes") {
    check(Bytes(1))
  }
}
