package com.sksamuel.avro4s.streams.input

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, InputStream}
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Using

object JsonStreamCompatibilityTest {
  case class Row(id: Int, label: String)
  val writer: Schema = SchemaBuilder.record("Row").fields().requiredInt("id").endRecord()
  def reader(default: String): Schema = SchemaBuilder.record("Row").fields()
    .requiredInt("id").name("label").`type`().stringType().stringDefault(default).endRecord()

  def input(n: Int): InputStream = new ByteArrayInputStream(s"""{"id":$n}""".getBytes(UTF_8))
}

class JsonStreamCompatibilityTest extends AnyFunSuite with Matchers {
  import JsonStreamCompatibilityTest.*

  test("5.3.0 clients can link the original copy, default getters and extractor") {
    val stream = classOf[AvroJsonInputStream[?]]
    val decoder = classOf[Decoder[?]]
    stream.getMethod("copy", classOf[InputStream], classOf[Schema], decoder).getReturnType shouldBe stream
    stream.getMethod("copy$default$1").getReturnType shouldBe classOf[InputStream]
    stream.getMethod("copy$default$2").getReturnType shouldBe classOf[Schema]
    AvroJsonInputStream.getClass.getMethod("unapply", stream).getReturnType shouldBe stream
  }

  test("an explicit reader schema is independent of the two product fields") {
    val source = input(7)
    val target = reader("from Avro")
    Using.resource(new AvroJsonInputStream[Row](source, writer, target)) { stream =>
      val AvroJsonInputStream(in, schema) = stream
      in should be theSameInstanceAs source
      schema should be theSameInstanceAs writer
      stream.productArity shouldBe 2
      stream.productElementNames.toList shouldBe List("in", "writerSchema")
      stream.singleEntity.get shouldBe Row(7, "from Avro")
      Using.resource(stream.copy[Row](in = input(8))) { copied =>
        copied.readerSchema should be theSameInstanceAs target
        copied.singleEntity.get shouldBe Row(8, "from Avro")
      }
      Using.resource(stream.copy[Row](in = input(9), readerSchema = reader("changed"))) { copied =>
        copied.singleEntity.get shouldBe Row(9, "changed")
      }
    }
  }

  test("a named writer replacement also updates an implicit reader") {
    val source = new ByteArrayInputStream("42".getBytes(UTF_8))
    Using.resource(new AvroJsonInputStream[Int](source, AvroSchema[Int])) { original =>
      val long = AvroSchema[Long]
      Using.resource(original.copy[Long](writerSchema = long)) { copied =>
        copied.readerSchema should be theSameInstanceAs long
        copied.singleEntity.get shouldBe 42L
      }
    }
  }
}

object JsonStreamCompatibilityProperties extends Properties("JSON stream compatibility") {
  import JsonStreamCompatibilityTest.*

  private val int = AvroSchema[Int]
  private val long = AvroSchema[Long]

  property("copying a 5.3.0 stream tracks a replacement writer and preserves the two-field pattern") =
    forAll { (n: Int) =>
      val json = n.toString.getBytes(UTF_8)
      val source = new ByteArrayInputStream(json)
      Using.resource(AvroJsonInputStream[Int](source, int)) { stream =>
        val AvroJsonInputStream(in, schema) = stream
        val replacement = new ByteArrayInputStream(json)
        Using.resource(stream.copy[Long](replacement, long)) { copied =>
          (in eq source) && (schema eq int) && (copied.readerSchema eq long) &&
            copied.singleEntity.get == n.toLong && stream.singleEntity.get == n
        }
      }
    }

  property("an explicit reader still supplies missing fields after a copy") =
    forAll(Gen.alphaNumStr, Gen.choose(Int.MinValue, Int.MaxValue)) { (value, n) =>
      val target = reader(value)
      Using.resource(AvroJsonInputStream[Row](input(n), writer, target)) { stream =>
        Using.resource(stream.copy[Row](in = input(n))) { copied =>
          (copied.readerSchema eq target) && copied.iterator.toList == List(Row(n, value))
        }
      }
    }
}
