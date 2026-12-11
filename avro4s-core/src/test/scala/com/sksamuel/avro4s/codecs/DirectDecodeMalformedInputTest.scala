package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters.*

object DirectDecodeMalformedInputTest {
  case class Item(value: Int)

  /** Rejects negative numbers, and counts how often it is called. */
  val calls = new AtomicInteger()
  given SchemaFor[Item] = SchemaFor[Int].forType[Item]
  given Decoder[Item] = Decoder[Int].map { i =>
    calls.incrementAndGet()
    if (i < 0) throw new IllegalArgumentException(s"negative $i") else Item(i)
  }

  case class Three(a: Item, b: Item, c: Item)
  case class Nested(first: Three, last: Item)
  case class Loose(items: List[Item] = Nil, n: Int)
}

/**
  * Malformed data must not cost more than on the generic path, which stops converting at the
  * first value that fails. So the direct readers read the rest without converting it: user
  * functions do not run, and a message full of malformed values builds one exception, not
  * one for each of them.
  */
class DirectDecodeMalformedInputTest extends AnyFunSuite with Matchers {
  import DirectDecodeMalformedInputTest.{*, given}
  import DirectDecodeSupport.*

  /** Checks that both paths give the same outcome. Returns the number of calls on the direct path. */
  private def callsOf[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): Int = {
    val (generic, _) = bothOutcomes(decoder, schema, bytes)
    calls.set(0)
    val reader = decoder.directReader(schema)
    val in = org.apache.avro.io.DecoderFactory.get().binaryDecoder(bytes, null)
    (outcome(normalize(DirectStreamReading.read(reader, in))), in.remainingBytes()) shouldBe generic
    calls.get
  }

  private val ints = SchemaBuilder.array().items().intType()

  test("a list of malformed values is converted up to the first failure") {
    val bytes = binaryOf(ints, (1 to 1000).map(-_).asJava) ++ binaryOf(ints, List(1).asJava)
    callsOf(Decoder[List[Item]], ints, bytes) shouldBe 1
    callsOf(Decoder[Vector[Item]], ints, bytes) shouldBe 1
    callsOf(Decoder[Set[Item]], ints, bytes) shouldBe 1
    callsOf(Decoder[Array[Item]], ints, bytes) shouldBe 1
    val later = binaryOf(ints, List(1, 2, -3, 4, 5).asJava)
    callsOf(Decoder[List[Item]], ints, later) shouldBe 3
  }

  test("a list of malformed values takes the default of its parameter after the first failure") {
    val schema = AvroSchema[Loose]
    val bytes = binaryOf(schema, recordOf(schema, "items" -> (1 to 1000).map(-_).asJava, "n" -> 7))
    callsOf(Decoder[Loose], schema, bytes) shouldBe 1
  }

  test("a map of malformed values converts few of them") {
    val schema = SchemaBuilder.map().values().intType()
    val bytes = binaryOf(schema, (1 to 1000).map(i => s"key-$i" -> -i).toMap.asJava)
    // One call to find the failure, and one for the entry that the generic path converts first.
    callsOf(Decoder[Map[String, Item]], schema, bytes) should be <= 2
  }

  test("a map converts the values behind a failed entry that a repeated key overwrites") {
    val schema = SchemaBuilder.map().values().intType()
    def entries(values: (String, Int)*) = rawBytes { e =>
      e.writeLong(values.size.toLong)
      values.foreach { (k, v) => e.writeString(k); e.writeInt(v) }
      e.writeLong(0L)
    }
    callsOf(Decoder[Map[String, Item]], schema, entries("a" -> -1, "b" -> 2, "c" -> 3, "a" -> 4)) should be > 1
    callsOf(Decoder[Map[String, Item]], schema, entries("a" -> -1, "b" -> 2, "a" -> -3, "c" -> 4))
    callsOf(Decoder[Map[String, Item]], schema, entries("a" -> 1, "b" -> -2, "c" -> -3, "b" -> 4, "d" -> -5))
  }

  test("a record converts no field behind the one that failed") {
    val schema = AvroSchema[Three]
    val bytes = binaryOf(schema, recordOf(schema, "a" -> 1, "b" -> -2, "c" -> -3))
    callsOf(Decoder[Three], schema, bytes) shouldBe 2
  }

  test("a record whose fields arrive in another order converts no field behind the one that failed") {
    val schema = SchemaBuilder.record("Three").fields().requiredInt("b").requiredInt("c").requiredInt("a").endRecord()
    // In the order of the constructor: a, and then b, which fails.
    callsOf(Decoder[Three], schema, binaryOf(schema, recordOf(schema, "a" -> 1, "b" -> -2, "c" -> -3))) shouldBe 2
    callsOf(Decoder[Three], schema, binaryOf(schema, recordOf(schema, "a" -> -1, "b" -> -2, "c" -> 3))) shouldBe 1
  }

  test("a failed nested record stops the records around it") {
    val schema = AvroSchema[Nested]
    val three = schema.getField("first").schema()
    val bytes = binaryOf(schema, recordOf(schema, "first" -> recordOf(three, "a" -> -1, "b" -> 2, "c" -> 3), "last" -> 4))
    callsOf(Decoder[Nested], schema, bytes) shouldBe 1
  }
}
