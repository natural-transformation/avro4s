package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.enums.EnumFixtures.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.jdk.CollectionConverters.*

object OldEnumDataTest {

  // The examples of enums whose symbols one cannot conclude from the source or the schema.
  enum Rank extends java.lang.Enum[Rank] { case Low; @AvroSortPriority(10) case High }

  sealed trait Animal
  object Wild { case object Wolf extends Animal; case object Bear extends Animal }
  sealed trait Pet extends Animal
  object Home { case object Cat extends Pet; case object Dog extends Pet }

  // A program that has had other sizes and shirts than today.
  enum Format { case Big, Normal, Little }
  object Format {
    object Converter {
      given Decoder[Format] = new Decoder[Format] {
        override def decode(schema: Schema): Any => Format = {
          require(schema.getEnumSymbols == java.util.List.of("Large", "Small", "Medium"), s"Not the schema of the old data: $schema")
          symbol => symbol.toString match {
            case "Large" => Format.Little
            case "Small" => Format.Normal
            case "Medium" => Format.Big
          }
        }
      }
      given Encoder[Format] = EnumCodec(EnumMapping.ByName)
    }
  }
  case class Item(id: Int, size: Format = Format.Normal)

  object Converter {
    import Format.Converter.given
    val decoder: Decoder[Item] = Decoder.derived[Item]
    val encoder: Encoder[Item] = Encoder.derived[Item]
  }
}

/** The steps under "Old enum data" in the README. */
class OldEnumDataTest extends AnyFunSuite with Matchers {
  import OldEnumDataTest.*

  /** Step 1: the symbol that each case is written as. */
  private def written[T](encoder: Encoder[T], schema: Schema)(values: T*): Map[String, String] =
    values.map(value => value.toString -> encoder.encode(schema)(value).toString).toMap

  test("an enum that extends java.lang.Enum: the derived schema does not say what is written") {
    val schema = AvroSchema[Rank]
    schema.getEnumSymbols.asScala shouldBe Seq("Low", "High")
    written(Encoder[Rank], schema)(Rank.values*) shouldBe Map("Low" -> "High", "High" -> "Low")
  }

  test("nested sealed traits: the order of the cases does not say what is written") {
    def animals(schema: Schema) = written(Encoder[Animal], schema)(Wild.Wolf, Wild.Bear, Home.Cat, Home.Dog)
    val inOrder = SchemaBuilder.enumeration("Animal").symbols("Wolf", "Bear", "Cat", "Dog")
    animals(inOrder).filter(_ == _) shouldBe empty
    val derived = animals(AvroSchema[Animal])
    derived.forall(_ == _) shouldBe true
  }

  test("data of a released version is read with what it wrote for each case, and written again by name") {
    val schema = schemaOf("reordered")
    written(Encoder[Size], schema.getField("size").schema)(Small, Medium, Large) shouldBe
      Map("Small" -> "Large", "Medium" -> "Small", "Large" -> "Medium")
    val items = {
      given Decoder[Item] = Converter.decoder
      AvroInputStream.data[Item].from(bytes("released/reordered.avro")).build.iterator.toList
    }
    val sizeOf = Map[Size, Format](Small -> Format.Little, Medium -> Format.Normal, Large -> Format.Big)
    items shouldBe Shirt.all.map(shirt => Item(shirt.id, sizeOf(shirt.size)))
    // Data with another schema is an error, and not the default of the field.
    given Decoder[Item] = Converter.decoder
    val other = AvroInputStream.data[Item].from(bytes("released/derived.avro")).build.tryIterator.toList
    other should have size Shirt.all.size
    other.foreach(_.failed.get.getMessage should include("Not the schema of the old data"))
    // With any order of the symbols, other programs find the right ones.
    val sizes = SchemaBuilder.enumeration("Format").symbols("Normal", "Little", "Big")
    val out = new ByteArrayOutputStream()
    val itemSchema = SchemaBuilder.record("Item").fields().requiredInt("id").name("size").`type`(sizes).noDefault().endRecord()
    val stream = AvroOutputStream.data[Item](itemSchema, Converter.encoder).to(out).build()
    stream.write(items)
    stream.close()
    plainRecords(out.toByteArray)._2.map(_.get("size").toString) shouldBe items.map(_.size.toString)
  }
}
