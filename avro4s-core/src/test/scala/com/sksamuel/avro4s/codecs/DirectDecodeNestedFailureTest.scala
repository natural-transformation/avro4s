package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.io.DecoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}

object DirectDecodeNestedFailureTest {
  case class Item(value: Int)
  given SchemaFor[Item] = SchemaFor[Int].forType[Item]
  given Decoder[Item] = Decoder[Int].map(i => if (i < 0) throw new IllegalArgumentException(s"negative $i") else Item(i))

  case class Bag(items: Map[String, Item], name: String)

  case class Checked(a: Int, b: String) {
    if (a < 0) throw new IllegalStateException(s"checked $a")
  }
  case class CheckedOuter(checked: Checked, name: String)

  // Each transient parameter has no default, which is an error when it is computed.
  case class TransientFirst(@AvroTransient(true) skipped: Int, a: Int, b: Item)
  case class TransientFirstOuter(inner: TransientFirst, name: String)
  case class TransientLast(b: Item, a: Int, @AvroTransient(true) skipped: Int)
  case class TransientLastOuter(inner: TransientLast, name: String)

  /** A type with a decoder of its own, which has no direct reader. */
  case class Level(value: Int)
  given SchemaFor[Level] = SchemaFor[Int].forType[Level]
  given Decoder[Level] = new Decoder[Level] {
    def decode(schema: Schema): Any => Level = { value =>
      val i = value.asInstanceOf[Int]
      if (i < 0) throw new IllegalArgumentException(s"level $i") else Level(i)
    }
  }
  case class LevelOuter(level: Option[Level], items: List[Int], name: String)

  case class Small(a: Int, z: Item)
}

/**
  * A failure inside a record must consume the rest of that record, whatever threw it. Then the
  * stream goes on with the next record. Each test has fields behind the one that fails, and
  * compares the direct path with the generic path on the same bytes.
  */
class DirectDecodeNestedFailureTest extends AnyFunSuite with Matchers {
  import DirectDecodeNestedFailureTest.{*, given}
  import DirectDecodeSupport.*

  /** What a stream of `size` records reads, which must be the same on both paths. */
  private def sameOutcomes[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte], size: Int): List[Any] = {
    val (generic, direct) = bothStreams(decoder, schema, bytes)
    direct shouldBe generic
    direct.size shouldBe size
    direct
  }

  private def outer(name: String, field: String, inner: Schema): Schema =
    SchemaBuilder.record(name).fields().name(field).`type`(inner).noDefault().requiredString("name").endRecord()

  test("a map with a second failure, which the generic path meets first") {
    // "b" is written before "a", but a HashMap gives "a" first.
    val bytes = rawBytes { e =>
      for ((b, a) <- Seq((-1, -2), (3, 4))) {
        e.writeLong(2L)
        e.writeString("b"); e.writeInt(b)
        e.writeString("a"); e.writeInt(a)
        e.writeLong(0L)
        e.writeString("name")
      }
    }
    val read = sameOutcomes(Decoder[Bag], AvroSchema[Bag], bytes, 2)
    read.head shouldBe Left((classOf[IllegalArgumentException], "negative -2"))
  }

  test("a constructor that throws, with the fields in another order") {
    val checked = SchemaBuilder.record("Checked").fields().requiredString("b").requiredInt("a").endRecord()
    val bytes = rawBytes(e => Seq(-1, 2).foreach { a => e.writeString("b"); e.writeInt(a); e.writeString("name") })
    val read = sameOutcomes(Decoder[CheckedOuter], outer("CheckedOuter", "checked", checked), bytes, 2)
    read.head shouldBe Left((classOf[IllegalStateException], "checked -1"))
  }

  // Two records. The item b of the first one fails.
  private def transients(name: String) = SchemaBuilder.record(name).fields().requiredInt("a").requiredInt("b").endRecord()
  private val twoTransients = rawBytes(e => Seq(-1, 2).foreach { b => e.writeInt(5); e.writeInt(b); e.writeString("name") })

  test("a transient parameter that cannot be computed, with the fields in another order") {
    // The transient parameter comes first, so it fails first.
    val schema = outer("TransientFirstOuter", "inner",
      SchemaBuilder.record("TransientFirst").fields().requiredInt("b").requiredInt("a").endRecord())
    val bytes = rawBytes(e => Seq(-1, 2).foreach { b => e.writeInt(b); e.writeInt(5); e.writeString("name") })
    val read = sameOutcomes(Decoder[TransientFirstOuter], schema, bytes, 2)
    read.foreach(_.toString should include("to define a default value"))
  }

  test("a transient parameter behind a field that fails is not computed, with the fields in another order") {
    val schema = outer("TransientLastOuter", "inner", transients("TransientLast"))
    val read = sameOutcomes(Decoder[TransientLastOuter], schema, twoTransients, 2)
    read.head shouldBe Left((classOf[IllegalArgumentException], "negative -1"))
    read(1).toString should include("to define a default value")
  }

  test("a decoder without a direct reader that throws") {
    val bytes = rawBytes(e => Seq(-1, 2).foreach { level =>
      e.writeIndex(1); e.writeInt(level)
      e.writeLong(1L); e.writeInt(7); e.writeLong(0L)
      e.writeString("name")
    })
    val read = sameOutcomes(Decoder[LevelOuter], AvroSchema[LevelOuter], bytes, 2)
    read shouldBe List(Left((classOf[IllegalArgumentException], "level -1")), Right(normalize(LevelOuter(Some(Level(2)), List(7), "name"))))
  }

  test("a reader can be serialized after it has read unused fields and failed") {
    val ints = SchemaBuilder.array().items().intType()
    val schema = SchemaBuilder.record("Small").fields().name("unused").`type`(ints).noDefault()
      .requiredInt("z").requiredInt("a").endRecord()
    def bytes(z: Int) = rawBytes { e => e.writeLong(1L); e.writeInt(9); e.writeLong(0L); e.writeInt(z); e.writeInt(1) }
    val reader = Decoder[Small].directReader(schema)
    def read(reader: DirectReader[Small], z: Int) = reader.read(DecoderFactory.get().binaryDecoder(bytes(z), null))
    read(reader, 3) shouldBe Small(1, Item(3))
    intercept[DirectDecodingFailure](read(reader, -3))

    val buffer = new ByteArrayOutputStream()
    new ObjectOutputStream(buffer).writeObject(reader)
    val copy = new ObjectInputStream(new ByteArrayInputStream(buffer.toByteArray)).readObject().asInstanceOf[DirectReader[Small]]
    read(copy, 3) shouldBe Small(1, Item(3))
    intercept[DirectDecodingFailure](read(copy, -3)).getCause.getMessage shouldBe "negative -3"
  }
}
