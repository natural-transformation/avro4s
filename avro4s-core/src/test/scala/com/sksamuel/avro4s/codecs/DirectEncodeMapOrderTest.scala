package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.encoders.{HashMapOrder, MapDirectWriter, MapEntries}
import com.sksamuel.avro4s.{AvroOutputStream, Encoder, ScratchEncoder}
import org.apache.avro.SchemaBuilder
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.io.EncoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream

/**
  * Map entries must come out in the order of the java.util.HashMap the generic path
  * builds. Small maps compute that order from the keys; the check of that emulation
  * runs once per JVM, and both ways of writing must give the generic bytes.
  */
class DirectEncodeMapOrderTest extends AnyFunSuite with Matchers {

  import DirectEncodeFixtures.*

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

  test("nested maps on a stream: the stream's collector is lent to one map at a time") {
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
    val failing = Encoder.mapEncoder[Int](using Encoder[Int].contramap[Int](n => if (n < 0) throw new IllegalStateException("bad value") else n))
    val writer = failing.directWriter(schema)
    val scratch = new ScratchEncoder(64)
    val bad = Map("a" -> 1, "b" -> -1)
    // The generic writer fails for a null key.
    val nullKey = Map("a" -> 1, (null: String) -> 2)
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
