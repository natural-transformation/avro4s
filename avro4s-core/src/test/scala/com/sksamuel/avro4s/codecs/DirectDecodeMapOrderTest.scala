package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.{MapDecoder, OptionDecoder}
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.apache.avro.io.EncoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.collection.mutable.ArrayBuffer
import scala.util.Random

/**
  * Direct map reading must give the same Scala map, in the same iteration order,
  * as MapDecoder over the java.util.HashMap of Avro's generic reader.
  * The maps are written by hand, so the wire order, blocks and repeated keys are under control.
  */
class DirectDecodeMapOrderTest extends AnyFunSuite with Matchers {
  import DirectDecodeSupport.*

  private val utf8Schema: Schema = SchemaBuilder.map().values().intType()
  private val stringSchema: Schema = {
    val schema = SchemaBuilder.map().values().intType()
    GenericData.setStringType(schema, GenericData.StringType.String)
    schema
  }
  private val decoder = Decoder[Map[String, Int]]

  /** Writes the entries in the given order, split into blocks of `blockSize` entries. */
  private def rawMap(entries: Seq[(String, Int)], blockSize: Int): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val enc = EncoderFactory.get().directBinaryEncoder(out, null)
    entries.grouped(math.max(1, blockSize)).foreach { block =>
      enc.writeLong(block.size.toLong)
      block.foreach { (k, v) => enc.writeString(k); enc.writeInt(v) }
    }
    enc.writeLong(0L)
    enc.flush()
    out.toByteArray
  }

  private def checkSame(entries: Seq[(String, Int)], blockSize: Int = 1000): Unit =
    for (schema <- List(utf8Schema, stringSchema)) {
      val bytes = rawMap(entries, blockSize)
      val expected = generic(decoder, schema, bytes)
      val actual = direct(decoder, schema, bytes)
      actual.toList shouldBe expected.toList
      actual.getClass shouldBe expected.getClass
    }

  private def counter(seen: ArrayBuffer[Int]): Decoder[Int] = new Decoder[Int] {
    override def decode(schema: Schema): Any => Int = value => {
      seen += value.asInstanceOf[Int]
      seen.size
    }
  }

  /** Fresh state on each path; only surviving values may reach the value decoder. */
  private def checkStateful[T](schema: Schema, bytes: Array[Byte], surviving: List[Int])
                              (element: ArrayBuffer[Int] => Decoder[T]): Unit = {
    def read(useDirect: Boolean): (Map[String, T], List[Int]) = {
      val seen = ArrayBuffer.empty[Int]
      val decoder = new MapDecoder[T](element(seen))
      val value = if (useDirect) direct(decoder, schema, bytes) else generic(decoder, schema, bytes)
      (value, seen.toList)
    }
    val (expected, expectedCalls) = read(useDirect = false)
    expectedCalls.sorted shouldBe surviving.sorted
    val (actual, actualCalls) = read(useDirect = true)
    actual.toList shouldBe expected.toList
    actualCalls shouldBe expectedCalls
  }

  // Strings made of "Aa" and "BB" blocks share one String hash code, and one Utf8 hash code.
  private def collidingKeys(blocks: Int): Seq[String] =
    (0 until (1 << blocks)).map(bits => (0 until blocks).map(b => if ((bits >> b & 1) == 1) "Aa" else "BB").mkString)

  test("small maps keep HashMap order, which Scala maps of up to four entries expose") {
    checkSame(Nil)
    checkSame(Seq("b" -> 1))
    checkSame(Seq("channel" -> 1, "campaign" -> 2, "locale" -> 3))
    checkSame(Seq("zeta" -> 1, "alpha" -> 2, "mid" -> 3, "é" -> 4))
    checkSame(Seq("Aa" -> 1, "BB" -> 2, "C#" -> 3))
  }

  test("random maps of many sizes, keys and block splits") {
    val random = new Random(20261208L)
    val pieces = "abcdefghijklmnopqrstuvwxyzAB0123456789-_éü日".map(_.toString) ++ Seq("😀", "𝄞")
    for (size <- (0 to 70) ++ Seq(96, 97, 150, 400)) {
      val keys = Iterator.continually {
        Seq.fill(random.nextInt(8))(pieces(random.nextInt(pieces.size))).mkString
      }.distinct.take(size).toSeq
      checkSame(keys.zipWithIndex, blockSize = 1 + random.nextInt(size + 1))
    }
  }

  test("non-ASCII keys, whose Utf8 hash comes from the UTF-8 bytes") {
    checkSame(Seq("é" -> 1, "😀" -> 2, "日本" -> 3, "e" -> 4, "ü" -> 5, "𝄞" -> 6))
  }

  test("colliding keys, including bins large enough to become trees") {
    checkSame(collidingKeys(2).zipWithIndex)
    checkSame(collidingKeys(3).zipWithIndex) // 8 keys in one bin
    checkSame(collidingKeys(4).zipWithIndex) // 16 keys in one bin: HashMap resizes and treeifies
    checkSame((collidingKeys(5) ++ (1 to 50).map(i => s"k$i")).zipWithIndex, blockSize = 7)
  }

  test("repeated keys keep the first position and the last value") {
    checkSame(Seq("a" -> 1, "b" -> 2, "a" -> 3))
    checkSame(Seq("x" -> 1, "y" -> 2, "z" -> 3, "w" -> 4, "v" -> 5, "x" -> 6, "y" -> 7), blockSize = 2)
  }

  test("custom value decoders assign IDs in the generic reader's map order") {
    for (schema <- List(utf8Schema, stringSchema);
         entries <- List(Seq("z" -> 0, "a" -> 0), Seq("z" -> 11, "a" -> 22))) {
      checkStateful(schema, rawMap(entries, 2), entries.map(_._2).toList)(counter)
    }
  }

  test("custom value decoders skip entries overwritten in later map blocks") {
    val entries = Seq("z" -> 11, "a" -> 22, "z" -> 33, "a" -> 44)
    for (schema <- List(utf8Schema, stringSchema)) {
      checkStateful(schema, rawMap(entries, 1), List(33, 44))(counter)
    }
  }

  test("mapped decoders inside optional map values keep order and skip overwritten entries") {
    val entries = Seq("z" -> 11, "a" -> 22, "z" -> 33)
    val bytes = rawBytes { out =>
      entries.foreach { (key, value) =>
        out.writeLong(1L)
        out.writeString(key)
        out.writeIndex(1)
        out.writeInt(value)
      }
      out.writeLong(0L)
    }
    for (stringKeys <- List(false, true)) {
      val optional = Schema.createUnion(Schema.create(Schema.Type.NULL), Schema.create(Schema.Type.INT))
      val schema = Schema.createMap(optional)
      if (stringKeys) GenericData.setStringType(schema, GenericData.StringType.String)
      checkStateful(schema, bytes, List(22, 33)) { seen =>
        val mapped = Decoder.IntDecoder.map { value => seen += value; seen.size }
        new OptionDecoder[Int](mapped)
      }
    }
  }
}
