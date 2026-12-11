package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Conversion, LogicalType, LogicalTypes, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.time.Instant
import java.util.UUID

object DirectDecodeGuardTest {
  case class Money(amount: BigDecimal, n: Int)
}

/**
  * One small input for each guard of the direct readers that ordinary data does not reach.
  * The direct path must give the outcome of the generic path, and leave the same input unread.
  */
class DirectDecodeGuardTest extends AnyFunSuite with Matchers {
  import DirectDecodeGuardTest.*
  import DirectDecodeSupport.*

  /** Compares both paths. Returns the outcome of one datum. */
  private def same[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): Either[Any, Any] = {
    val (generic, direct) = bothOutcomes(decoder, schema, bytes)
    direct shouldBe generic
    direct.asInstanceOf[(Either[Any, Any], Int)]._1
  }

  private val uuids = SchemaBuilder.map().values().stringType()
  private val good = "123e4567-e89b-12d3-a456-426614174000"

  /** A map of strings, written as these blocks of entries. */
  private def mapOf(blocks: Seq[(String, String)]*): Array[Byte] = rawBytes { e =>
    blocks.foreach { block =>
      e.writeLong(block.size.toLong)
      block.foreach { (k, v) => e.writeString(k); e.writeString(v) }
    }
    e.writeLong(0L)
  }

  /** The hash code of a Utf8 key, spread over the bins as HashMap does it. */
  private def spread(key: String): Int = {
    val hash = key.getBytes.foldLeft(1)((h, b) => h * 31 + b)
    hash ^ (hash >>> 16)
  }

  test("nine keys in one bin make HashMap resize early, so another value fails first") {
    val keys = for (a <- 'a' to 'z'; b <- 'a' to 'z'; key = s"$a$b"; if (spread(key) & 15) == 0) yield key
    val (high, low) = keys.partition(key => (spread(key) & 16) != 0)
    val nine = high.take(4) ++ low.take(5)
    nine.size shouldBe 9
    same(Decoder[Map[String, UUID]], uuids, mapOf(nine.map(k => k -> s"bad-$k"))).isLeft shouldBe true
  }

  test("a failed map value that a repeated key overwrites is not an error") {
    same(Decoder[Map[String, UUID]], uuids, mapOf(Seq("a" -> "bad", "b" -> good, "a" -> good))).isRight shouldBe true
  }

  test("failing values in a map that grows over several blocks") {
    val blocks = Seq(Seq("k0" -> "bad-0"), (1 to 6).map(i => s"k$i" -> s"bad-$i"))
    same(Decoder[Map[String, UUID]], uuids, mapOf(blocks*)).isLeft shouldBe true
  }

  test("the second block of an array is checked too") {
    val bytes = rawBytes { e => e.writeLong(1L); e.writeInt(7); e.writeLong(500L); e.writeInt(7) }
    same(Decoder[List[Int]], SchemaBuilder.array().items().intType(), bytes).isLeft shouldBe true
  }

  test("a build function that fails leaves the input at the next datum") {
    val inner = Decoder.iterableDecoder[Int, List](Decoder[Int], values =>
      if (values.isEmpty) throw new IllegalStateException("empty") else values.toList)
    val outer = Decoder.iterableDecoder[List[Int], List](inner, _.toList)
    // [[], [1]]: the first inner list fails. The second one must still be read.
    val bytes = rawBytes { e => e.writeLong(2L); e.writeLong(0L); e.writeLong(1L); e.writeInt(1); e.writeLong(0L); e.writeLong(0L) }
    same(outer, SchemaBuilder.array().items(SchemaBuilder.array().items().intType()), bytes) shouldBe
      Left((classOf[IllegalStateException], "empty"))
  }

  test("an option whose null branch is the last one") {
    val schema = SchemaBuilder.unionOf().intType().and().nullType().endUnion()
    same(Decoder[Option[Int]], schema, rawBytes { e => e.writeIndex(0); e.writeInt(5) }) shouldBe Right(normalize(Some(5)))
    same(Decoder[Option[Int]], schema, rawBytes(_.writeIndex(1))) shouldBe Right(None)
  }

  test("a union index one past the last branch") {
    val schema = SchemaBuilder.unionOf().nullType().and().intType().endUnion()
    same(Decoder[Option[Int]], schema, rawBytes(_.writeIndex(2))).isLeft shouldBe true
  }

  test("a STRING schema whose logical type has a registered conversion") {
    val name = "direct-decode-test-upper-case"
    val upperCase = new Conversion[String] {
      override def getConvertedType: Class[String] = classOf[String]
      override def getLogicalTypeName: String = name
      override def fromCharSequence(value: CharSequence, schema: Schema, tpe: LogicalType): String = value.toString.toUpperCase
    }
    val schema = new LogicalType(name).addToSchema(Schema.create(Schema.Type.STRING))
    withConversions(upperCase) {
      same(Decoder[String], schema, rawBytes(_.writeString("abc"))) shouldBe Right("ABC")
    }
  }

  test("an empty decimal fails after its record was read") {
    val bytes = rawBytes { e => e.writeBytes(Array.emptyByteArray); e.writeInt(7) }
    same(Decoder[Money], AvroSchema[Money], bytes).isLeft shouldBe true
  }

  test("a bytes length beyond the input") {
    val bytes = rawBytes { e => e.writeLong(5L); e.writeFixed("abc".getBytes) }
    same(Decoder[Array[Byte]], Schema.create(Schema.Type.BYTES), bytes).isLeft shouldBe true
  }

  test("an Instant in microseconds keeps the fraction of its second") {
    val schema = LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG))
    for (micros <- List(1765200000123456L, 1L, -1L, -1765200000123456L))
      same(Decoder[Instant], schema, rawBytes(_.writeLong(micros))) shouldBe
        Right(Instant.ofEpochSecond(micros / 1000000, micros % 1000000 * 1000))
  }
}
