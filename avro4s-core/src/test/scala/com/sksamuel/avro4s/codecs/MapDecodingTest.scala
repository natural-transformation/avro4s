package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.Decoder
import com.sksamuel.avro4s.decoders.MapDecoder
import org.apache.avro.Schema
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/** The Scala map that a Java map becomes: its class, the order of its entries, and the values. */
class MapDecodingTest extends AnyFunSuite with Matchers {

  private val schema = Schema.createMap(Schema.create(Schema.Type.INT))
  private val decode = Decoder[Map[String, Int]].decode(schema)

  /** What Map.newBuilder gives for these entries, in this order. */
  private def check(entries: (Any, Int)*): Unit = {
    val javaMap = new java.util.LinkedHashMap[Any, Any]
    entries.foreach((key, value) => javaMap.put(key, value))
    javaMap.size shouldBe entries.size
    val expected = entries.foldLeft(Map.newBuilder[String, Int]) { case (builder, (key, value)) => builder += key.toString -> value }.result()
    val decoded = decode(javaMap)
    decoded.getClass shouldBe expected.getClass
    decoded.toList shouldBe expected.toList
  }

  test("maps of every small size") {
    for (size <- 0 to 40) withClue(s"$size entries: ") {
      val entries = (1 to size).reverse.map(i => s"key-$i" -> i)
      check(entries*)
      check(entries.map((key, value) => new Utf8(key) -> value)*)
    }
  }

  test("keys with the same text: the last value, in the place of the first") {
    // A Utf8 and a String with the same text are different keys of a Java map.
    def both(keys: String*) = keys.zipWithIndex.map((key, i) => (new Utf8(key): Any) -> i) ++ keys.reverse.zipWithIndex.map((key, i) => (key: Any) -> (100 + i))
    for (count <- 1 to 8) withClue(s"$count keys: ")(check(both("zyxwvuts".take(count).map(_.toString)*)*))
  }

  test("keys with the same hash") {
    // "Aa" and "BB" have the same hash code.
    val keys = for (a <- Seq("Aa", "BB"); b <- Seq("Aa", "BB"); c <- Seq("Aa", "BB")) yield a + b + c
    keys.map(_.hashCode).distinct should have size 1
    for (count <- 1 to keys.size) check(keys.take(count).zipWithIndex*)
  }

  test("a map that another thread changes keeps the values that were decoded") {
    def entries(of: (String, Int)*) = {
      val map = new java.util.LinkedHashMap[Any, Any]
      of.foreach((key, value) => map.put(key, value))
      map.entrySet
    }
    var first = true
    // It says that it is larger than it is, and has other entries when it is asked for the second time.
    val changing = new java.util.AbstractMap[Any, Any] {
      override def size: Int = 5
      override def entrySet: java.util.Set[java.util.Map.Entry[Any, Any]] =
        if (first) { first = false; entries("a" -> 1, "b" -> 2) } else entries("c" -> 3)
    }
    decode(changing) shouldBe Map("a" -> 1, "b" -> 2)
  }

  test("each value is decoded once, and none after one that fails") {
    var decoded = List.empty[Int]
    val value = Decoder[Int].map { n => decoded = decoded :+ n; if (n == 99) sys.error("99") else n }
    val decode = new MapDecoder(value).decode(schema)
    for (texts <- 1 to 8; size <- Seq(1, 4, 5, 8, 9)) withClue(s"$size keys with $texts texts: ") {
      // Keys with the same text are different keys of this map.
      val map = new java.util.IdentityHashMap[Any, Any]
      (1 to size).foreach(n => map.put(new String(s"k${n % texts}"), n))
      decoded = Nil
      decode(map)
      decoded.sorted shouldBe (1 to size).toList
    }
    val failing = new java.util.LinkedHashMap[Any, Any]
    (1 to 9).foreach(n => failing.put(s"k$n", if (n == 3) 99 else n))
    decoded = Nil
    intercept[RuntimeException](decode(failing)).getMessage shouldBe "99"
    decoded shouldBe List(1, 2, 99)
  }

  test("a null key is an error") {
    for (size <- Seq(1, 6)) {
      val map = new java.util.HashMap[Any, Any]
      (1 until size).foreach(n => map.put(s"k$n", n))
      map.put(null, 0)
      intercept[NullPointerException](decode(map))
    }
  }
}
