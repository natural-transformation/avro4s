package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll

import scala.jdk.CollectionConverters.*
import scala.util.Using

object CollectionEvolutionProperties extends Properties("Collection schema evolution") {
  import CollectionEvolutionTest.*

  @AvroName("Item") @AvroNamespace("evolution")
  case class WithQuantity(id: Int, quantity: Int = 1)

  property("the writer schema preserves every item and fills missing fields from Scala defaults") =
    forAll { (ids: List[Int]) =>
      val items = ids.map(ItemV1.apply)
      val bytes = binary(items)
      val file = data(items)
      def reads[A](expected: List[A])(using Decoder[List[A]]): Boolean = {
        val input = AvroInputStream.binary[List[A]].from(bytes).build(writer, writer)
        Using.resource(input)(_.iterator.toList) == List(expected) &&
          Using.resource(AvroInputStream.data[List[A]].from(file).build)(_.iterator.toList) == List(expected)
      }

      reads(ids.map(id => ItemV2(id, None))) && reads(ids.map(id => WithQuantity(id, 1)))
    }

  property("explicitly widening map values preserves all keys and values in binary and data files") =
    forAll { (entries: Map[Int, Int]) =>
      val values = entries.map((k, v) => k.toString -> v)
      val schema = AvroSchema[Map[String, Int]]
      val expected = entries.map((k, v) => k.toString -> v.toDouble)
      def widened(input: AvroInputStream[Map[String, Int]]) =
        Using.resource(input)(_.iterator.map(_.map((k, v) => k -> v.toDouble)).toList)

      widened(AvroInputStream.binary[Map[String, Int]].from(binary(values)).build(schema, schema)) == List(expected) &&
        widened(AvroInputStream.data[Map[String, Int]].from(data(values)).build) == List(expected)
    }

  property("map entries keep their keys and ids and each old record receives the added default") =
    forAll { (entries: Map[Int, Int]) =>
      val schema = AvroSchema[Map[String, ItemV1]]
      val values = entries.map((key, id) => s"商品$key" -> ItemV1(id))
      val expected = entries.map((key, id) => s"商品$key" -> WithWeight(id, 0.25))
      val records = values.map { (key, item) =>
        key -> DirectDecodeSupport.recordOf(schema.getValueType, "id" -> item.id)
      }
      val bytes = DirectDecodeSupport.binaryOf(schema, records.asJava)
      val input = AvroInputStream.binary[Map[String, WithWeight]].from(bytes).build(schema, schema)
      val file = data(values, values)
      Using.resource(input)(_.iterator.toList) == List(expected) &&
        Using.resource(AvroInputStream.data[Map[String, WithWeight]].from(file).build)(_.iterator.toList) ==
          List(expected, expected)
    }

  property("the writer schema reads each zero-byte null as None without a union tag") =
    forAll(Gen.choose(0, 256)) { count =>
      val bytes = DirectDecodeSupport.binaryOf(nulls, java.util.Collections.nCopies(count, null))
      val input = AvroInputStream.binary[List[Option[String]]].from(bytes).build(nulls, nulls)
      Using.resource(input)(_.iterator.toList) == List(List.fill(count)(None))
    }
}
