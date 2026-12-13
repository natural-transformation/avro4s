package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, EOFException}
import scala.util.Using

object CollectionEvolutionTest {
  @AvroName("Item") @AvroNamespace("evolution")
  case class ItemV1(id: Int)

  @AvroName("Item") @AvroNamespace("evolution")
  case class ItemV2(id: Int, note: Option[String] = None)

  @AvroName("Item") @AvroNamespace("evolution")
  case class WithWeight(id: Int, weight: Double = 0.25)

  val writer = AvroSchema[List[ItemV1]]
  val reader = AvroSchema[List[ItemV2]]
  val nulls = Schema.createArray(Schema.create(Schema.Type.NULL))

  def binary[A: SchemaFor: Encoder](value: A): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.binary[A].to(out).build())(_.write(value))
    out.toByteArray
  }

  def data[A: SchemaFor: Encoder](values: A*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.data[A].to(out).build())(stream => values.foreach(stream.write))
    out.toByteArray
  }
}

/** AVRO-4361 also affects non-numeric arrays and the classic map reader. */
class CollectionEvolutionTest extends AnyFunSuite with Matchers {
  import CollectionEvolutionTest.*

  private def bothReaders(check: Boolean => Unit): Unit = {
    val previous = GenericData.get.isFastReaderEnabled
    try for (fast <- List(true, false)) {
      GenericData.get.setFastReaderEnabled(fast)
      withClue(s"fast reader = $fast: ")(check(fast))
    } finally GenericData.get.setFastReaderEnabled(previous)
  }

  private def expectGuard(message: String)(read: => Any): Unit = {
    val error = intercept[Exception](read)
    val causes = Iterator.iterate(error: Throwable)(_.getCause).takeWhile(_ != null)
    withClue(error) {
      causes.exists {
        case e: EOFException => Option(e.getMessage).exists(_.contains(message))
        case _ => false
      } shouldBe true
    }
  }

  test("adding an optional field can reject a compact array in binary input or at a data-file block end") {
    val items = List(ItemV1(1), ItemV1(2), ItemV1(3))
    val expected = items.map(i => ItemV2(i.id))
    val bytes = binary(items)
    val file = data(items, items)
    bothReaders { _ =>
      val input = AvroInputStream.binary[List[ItemV2]]
      Using.resource(input.from(bytes).build(writer, reader)) { s =>
        expectGuard("Collection claims 3")(s.iterator.next())
      }
      Using.resource(input.from(new ByteArrayInputStream(bytes)).build(writer, reader)) { s =>
        expectGuard("Collection claims 3")(s.iterator.next())
      }
      Using.resource(input.from(bytes).build(writer, writer))(_.iterator.toList) shouldBe List(expected)

      // The next datum contributes enough remaining bytes for the first check to pass.
      val records = AvroInputStream.data[List[ItemV2]]
      Using.resource(records.from(file).buildWithReaderSchema(reader)) { stream =>
        val it = stream.iterator
        it.next() shouldBe expected
        expectGuard("Collection claims 3")(it.next())
      }
      Using.resource(records.from(file).build)(_.iterator.toList) shouldBe List(expected, expected)
    }
  }

  test("only the classic reader rejects a compact map when promoting its values to double") {
    val values = Map("a" -> 1, "b" -> 2, "c" -> 3)
    val expected = Map("a" -> 1.0, "b" -> 2.0, "c" -> 3.0)
    val ints = AvroSchema[Map[String, Int]]
    val doubles = AvroSchema[Map[String, Double]]
    val bytes = binary(values)
    val file = data(values)
    bothReaders { fast =>
      def check(stream: AvroInputStream[Map[String, Double]]): Unit = Using.resource(stream) { s =>
        if (fast) s.iterator.next() shouldBe expected
        else expectGuard("Map claims 3")(s.iterator.next())
      }
      check(AvroInputStream.binary[Map[String, Double]].from(bytes).build(ints, doubles))
      check(AvroInputStream.data[Map[String, Double]].from(file).buildWithReaderSchema(doubles))

      def widen(stream: AvroInputStream[Map[String, Int]]) =
        Using.resource(stream)(_.iterator.next().map((key, value) => key -> value.toDouble))
      widen(AvroInputStream.binary[Map[String, Int]].from(bytes).build(ints, ints)) shouldBe expected
      widen(AvroInputStream.data[Map[String, Int]].from(file).build) shouldBe expected
    }
  }

  test("the writer schema reads compact maps of records with an added field in both reader modes") {
    val values = Map("a" -> ItemV1(1), "b" -> ItemV1(2), "c" -> ItemV1(3))
    val expected = values.map((key, item) => key -> WithWeight(item.id, 0.25))
    val oldSchema = AvroSchema[Map[String, ItemV1]]
    val newSchema = AvroSchema[Map[String, WithWeight]]
    val bytes = binary(values)
    val file = data(values)
    bothReaders { fast =>
      def resolved(stream: AvroInputStream[Map[String, WithWeight]]): Unit = Using.resource(stream) { s =>
        if (fast) s.iterator.toList shouldBe List(expected)
        else expectGuard("Map claims 3")(s.iterator.next())
      }

      val input = AvroInputStream.binary[Map[String, WithWeight]]
      val records = AvroInputStream.data[Map[String, WithWeight]]
      resolved(input.from(bytes).build(oldSchema, newSchema))
      resolved(records.from(file).buildWithReaderSchema(newSchema))
      Using.resource(input.from(bytes).build(oldSchema, oldSchema))(_.iterator.toList) shouldBe List(expected)
      Using.resource(records.from(file).build)(_.iterator.toList) shouldBe List(expected)
    }
  }

  test("reading an array of nulls as a nullable union counts tags absent from the writer data") {
    val nullable = AvroSchema[List[Option[String]]]
    val bytes = Array[Byte](6, 0) // Three nulls occupy no bytes between the count and terminator.
    bothReaders { _ =>
      val input = AvroInputStream.binary[List[Option[String]]]
      Using.resource(input.from(bytes).build(nulls, nullable)) { s =>
        expectGuard("Collection claims 3")(s.iterator.next())
      }
      Using.resource(input.from(bytes).build(nulls, nulls))(_.iterator.next()) shouldBe List(None, None, None)
    }
  }
}
