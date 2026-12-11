package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.{ArrayDecoder, MapDecoder, OptionDecoder, RecordDecoder}
import magnolia1.{CaseClass, SealedTrait}
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.GenericDatumWriter
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream

object DirectDecodeSubclassTest {
  class UpperKeys extends MapDecoder[Int](Decoder[Int]) {
    override def decode(schema: Schema): Any => Map[String, Int] = {
      val decode = super.decode(schema)
      value => decode(value).map((k, v) => k.toUpperCase -> v)
    }
  }

  class Doubling extends ArrayDecoder[Int](Decoder[Int]) {
    override def decode(schema: Schema): Any => Array[Int] = {
      val decode = super.decode(schema)
      value => decode(value).map(_ * 2)
    }
  }

  class ZeroIsNone extends OptionDecoder[Int](Decoder[Int]) {
    override def decode(schema: Schema): Any => Option[Int] = {
      val decode = super.decode(schema)
      value => decode(value).filter(_ != 0)
    }
  }

  case class Holder(tags: Map[String, Int], numbers: Array[Int], maybe: Option[Int])
  case class Point(x: Int, y: Int)

  /** A user's own derivation. It adds a step after the built-in record decoder. */
  object AbsDerivation extends magnolia1.Derivation[Decoder] {
    override def join[T](ctx: CaseClass[Decoder, T]): Decoder[T] = new RecordDecoder[T](ctx) {
      override def decode(schema: Schema): Any => T = {
        val decode = super.decode(schema)
        value => decode(value) match {
          case Point(x, y) => Point(math.abs(x), math.abs(y)).asInstanceOf[T]
          case other => other
        }
      }
    }
    override def split[T](ctx: SealedTrait[Decoder, T]): Decoder[T] = throw new UnsupportedOperationException
  }
}

/**
  * The built-in decoder classes are public and open. A subclass that overrides `decode`
  * must be called by the streams too, although they read built-in types directly.
  */
class DirectDecodeSubclassTest extends AnyFunSuite with Matchers {
  import DirectDecodeSubclassTest.*
  import DirectDecodeSupport.{binaryOf, rawBytes, recordOf}

  private def readAll[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): List[T] =
    AvroInputStream.binary[T](using decoder).from(bytes).build(schema, schema).iterator.toList

  test("a subclass of MapDecoder that overrides decode") {
    val schema = SchemaBuilder.map().values().intType()
    readAll(new UpperKeys, schema, binaryOf(schema, java.util.Map.of("a", 1))) shouldBe List(Map("A" -> 1))
  }

  test("a subclass of ArrayDecoder that overrides decode") {
    val schema = SchemaBuilder.array().items().intType()
    readAll(new Doubling, schema, binaryOf(schema, java.util.List.of(1, 2))).map(_.toList) shouldBe List(List(2, 4))
  }

  test("a subclass of OptionDecoder that overrides decode") {
    val schema = SchemaBuilder.unionOf().nullType().and().intType().endUnion()
    readAll(new ZeroIsNone, schema, binaryOf(schema, 0, 5, null)) shouldBe List(None, Some(5), None)
  }

  test("a subclass of RecordDecoder that overrides decode") {
    val schema = AvroSchema[Point]
    val bytes = binaryOf(schema, recordOf(schema, "x" -> -1, "y" -> 2), recordOf(schema, "x" -> 3, "y" -> -4))
    readAll(AbsDerivation.derived[Point], schema, bytes) shouldBe List(Point(1, 2), Point(3, 4))
  }

  test("subclasses as the field decoders of a derived record") {
    given Decoder[Map[String, Int]] = new UpperKeys
    given Decoder[Array[Int]] = new Doubling
    given Decoder[Option[Int]] = new ZeroIsNone
    val schema = AvroSchema[Holder]
    val bytes = binaryOf(schema, recordOf(schema,
      "tags" -> java.util.Map.of("a", 1), "numbers" -> java.util.List.of(21), "maybe" -> 0))
    val read = readAll(Decoder[Holder], schema, bytes)
    read.map(h => (h.tags, h.numbers.toList, h.maybe)) shouldBe List((Map("A" -> 1), List(42), None))
  }

  test("a subclass read by a data stream") {
    val schema = SchemaBuilder.map().values().intType()
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[Any](new GenericDatumWriter[Any](schema)).create(schema, out)
    writer.append(java.util.Map.of("a", 1))
    writer.close()
    AvroInputStream.data[Map[String, Int]](using new UpperKeys).from(out.toByteArray).build.iterator.toList shouldBe
      List(Map("A" -> 1))
  }
}
