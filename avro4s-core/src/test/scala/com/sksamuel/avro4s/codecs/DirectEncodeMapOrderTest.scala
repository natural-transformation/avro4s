package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.encoders.{HashMapOrder, MapDirectWriter, MapEntries}
import com.sksamuel.avro4s.{AvroOutputStream, Decoder, Encoder, ScratchEncoder}
import org.apache.avro.SchemaBuilder
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.io.EncoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.collection.immutable.TreeMap
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.*

object DirectEncodeMapOrderTest {
  // Distinct instances of the same string can be different keys under a
  // sorted map's Ordering. The generic writer compares them by String.equals.
  def ordered[T](pairs: List[(String, T)]): Map[String, T] = {
    val positions = new java.util.IdentityHashMap[String, Integer]()
    val entries = pairs.zipWithIndex.map { case ((key, value), index) =>
      val fresh = new String(key)
      positions.put(fresh, index)
      fresh -> value
    }
    TreeMap.from(entries)(using Ordering.by((s: String) => positions.get(s).intValue))
  }
}

/**
  * Map entries must come out in the order of the java.util.HashMap the generic path
  * builds. Small maps compute that order from the keys; the check of that emulation
  * runs once per JVM, and both ways of writing must give the generic bytes.
  */
class DirectEncodeMapOrderTest extends AnyFunSuite with Matchers {

  import DirectEncodeFixtures.*
  import DirectEncodeMapOrderTest.ordered

  private val schema = SchemaBuilder.map.values.intType
  private val maps = Encoder[Map[String, Int]]
  private val sameHash = (for (a <- Seq("Aa", "BB"); b <- Seq("Aa", "BB"); c <- Seq("Aa", "BB")) yield a + b + c).toList
  private val sameBucket = Iterator.from(0).map(i => s"b$i").filter(HashMapOrder.bucketOf(_) == 3).take(12).toList

  private def samples: Seq[Map[String, Int]] =
    (0 to 200).filter(n => n <= 20 || n % 25 == 0).flatMap { n =>
      Seq(
        (0 until n).map(i => s"key-$i" -> i).toMap,
        (sameHash ++ sameBucket).take(n).zipWithIndex.toMap,
        (sameBucket ++ sameHash).reverse.take(n).zipWithIndex.toMap ++ (0 until n / 2).map(i => s"x$i" -> -i))
    }

  /** One map written by the map writer with the order forced one way. */
  private def written(value: Map[String, Int], emulate: Boolean): Array[Byte] = {
    val writer = maps.directWriter(schema).asInstanceOf[MapDirectWriter[Int]]
    val scratch = new ScratchEncoder(8)
    writer.writeWith(value, scratch, emulate)
    val out = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(out, null)
    scratch.copyTo(binary)
    binary.flush()
    out.toByteArray
  }

  test("the emulated order is checked against a real HashMap and holds on this JVM") {
    HashMapOrder.Check.emulationHolds shouldBe true
    HashMapOrder.agreesWithHashMap(HashMapOrder.emulatedOrder) shouldBe true
  }

  test("the check rejects an order that is not the HashMap's") {
    HashMapOrder.agreesWithHashMap(keys => keys) shouldBe false
    HashMapOrder.agreesWithHashMap(keys => keys.reverse) shouldBe false
    // The same buckets, but the entries of a bucket in reverse insertion order.
    HashMapOrder.agreesWithHashMap(keys =>
      (0 until HashMapOrder.Buckets).flatMap(b => keys.filter(HashMapOrder.bucketOf(_) == b).reverse).toArray) shouldBe false
  }

  test("the sample key sets include equal hashes and full buckets") {
    val sets = HashMapOrder.sampleKeySets
    sets.exists(keys => keys.length == HashMapOrder.SmallMap && keys.map(_.hashCode).distinct.length == 1) shouldBe true
    sets.exists(keys => keys.length == HashMapOrder.SmallMap && keys.map(HashMapOrder.bucketOf).distinct.length == 1 &&
      keys.map(_.hashCode).distinct.length == keys.length) shouldBe true
  }

  test("both ways of writing a map give the generic bytes, for 0 to 200 entries") {
    samples.foreach { value =>
      val expected = genericBytes(maps, schema, value)
      withClue(s"map $value: ") {
        written(value, emulate = true) shouldBe expected
        written(value, emulate = false) shouldBe expected
      }
    }
  }

  for (size <- List(2, 8, 9, 20)) {
    test(s"the wire count and values follow string equality for $size custom-ordered entries") {
      val pairs = List("Aa" -> 1) ++ List.tabulate(size - 2)(i => s"k$i" -> i) ++ List("Aa" -> 42)
      val value = ordered(pairs)
      value.size shouldBe size
      val expected = genericBytes(maps, schema, value)
      DirectDecodeSupport.generic(Decoder[Map[String, Int]], schema, expected) shouldBe pairs.toMap
      written(value, emulate = true) shouldBe expected
      written(value, emulate = false) shouldBe expected
      directBufferedBytes(maps, schema, value) shouldBe expected
    }
  }

  test("a duplicate key cannot hide the error of an overwritten value") {
    val pairs = List("dup" -> (null: String)) ++ List.tabulate(7)(i => s"k$i" -> "ok") ++ List("dup" -> "valid")
    val value = ordered(pairs)
    val strings = Encoder[Map[String, String]]
    val stringMap = SchemaBuilder.map.values.stringType
    val expected = intercept[Exception](genericBytes(strings, stringMap, value))
    intercept[Exception](directBytes(strings, stringMap, value)).getClass shouldBe expected.getClass
  }

  test("binary streams encode custom map values in Scala iteration order before ordering entries") {
    val values = List(
      Map("z" -> 1, "a" -> 2, "m" -> 3),
      (0 until 100).map(i => s"key-$i" -> i).toMap,
      ordered(List("dup" -> 1, "other" -> 2, "dup" -> 3)))
    for (value <- values) withClue(s"${value.size} entries: ") {
      val javaMap = new java.util.HashMap[String, Int]()
      value.foreach { case (key, entry) => javaMap.put(key, entry) }
      // Both the small-map and large-map paths must encounter a different wire order.
      value.keys.toList should not be javaMap.keySet().asScala.toList

      def write(direct: Boolean): (Array[Byte], List[Int]) = {
        val seen = ArrayBuffer.empty[Int]
        val counter: Encoder[Int] = Encoder { entry =>
          seen += entry
          Integer.valueOf(seen.size)
        }
        val encoder = Encoder.mapEncoder[Int](using counter)
        val bytes = if (direct) {
          val out = new ByteArrayOutputStream()
          val stream = AvroOutputStream.binary[Map[String, Int]](schema, encoder).to(out).build()
          try stream.write(value) finally stream.close()
          out.toByteArray
        } else genericBytes(encoder, schema, value)
        (bytes, seen.toList)
      }

      val (expectedBytes, expectedOrder) = write(direct = false)
      expectedOrder shouldBe value.values.toList
      val (actualBytes, actualOrder) = write(direct = true)
      actualOrder shouldBe expectedOrder
      actualBytes shouldBe expectedBytes
    }
  }

  test("nested maps on a stream keep generic entry order at both levels") {
    val nested = Encoder[Map[String, Map[String, Int]]]
    val nestedSchema = SchemaBuilder.map.values.map.values.intType
    val values = Seq(
      Map("a" -> Map("x" -> 1, "y" -> 2), "Aa" -> Map.empty[String, Int], "BB" -> sameHash.zipWithIndex.toMap),
      Map.empty[String, Map[String, Int]],
      sameBucket.take(8).map(k => k -> Map(k -> 1)).toMap)
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Map[String, Map[String, Int]]](nestedSchema, nested).to(out).build()
    values.foreach(stream.write)
    stream.close()
    val expected = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(expected, null)
    values.foreach(v => new GenericDatumWriter[Any](nestedSchema).write(nested.encode(nestedSchema)(v), binary))
    binary.flush()
    out.toByteArray shouldBe expected.toByteArray
  }

  test("a failed map frees the stream's collector and leaves it empty") {
    val writer = Encoder[Map[String, String]].directWriter(SchemaBuilder.map.values.stringType)
    val scratch = new ScratchEncoder(64)
    val bad = Map("a" -> "ok", "b" -> (null: String))
    // The generic writer fails for a null key.
    val nullKey = Map("a" -> "ok", (null: String) -> "bad key")
    for (map <- Seq(bad, nullKey)) withClue(s"$map: ") {
      intercept[Exception](writer.write(map, scratch))
      val collector = scratch.mapEntries
      collector.hasNullKey shouldBe false
      collector.key(0) shouldBe null
      // The next map gets this collector. One that is still in use is not lent again.
      MapEntries.acquire(scratch, 1) should be theSameInstanceAs collector
      collector.release()
    }
  }
}
