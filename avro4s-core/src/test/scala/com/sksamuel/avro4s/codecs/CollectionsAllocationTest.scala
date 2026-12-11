package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.encoders.MapEncoder
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.*

/**
  * Pins the behaviour of the direct (allocation-light) collection paths:
  * sequence encoding into one array, Java list, List and array decoding
  * straight into the target, and map encoding without per-entry tuples.
  */
class CollectionsAllocationTest extends AnyFunSuite with Matchers {
  private val intSchema = Schema.create(Schema.Type.INT)
  private val arraySchema = Schema.createArray(intSchema)
  private val mapSchema = Schema.createMap(intSchema)

  // Sizes around the tiny (4) and short-List (16) limits, the growth steps of the List
  // encoder, the 32-element Vector block and the Vector2/Vector3 limits.
  private val sizes = List(0, 1, 2, 3, 4, 5, 16, 17, 18, 31, 32, 33, 64, 65, 1024, 1025, 40000)

  private def input(size: Int): List[Int] = List.tabulate(size)(i => 1000 + i % 37)

  private def javaList(values: List[Int]): java.util.List[Integer] = {
    val list = new java.util.ArrayList[Integer](values.size)
    values.foreach(v => list.add(Integer.valueOf(v)))
    list
  }

  private def genericArray(values: List[Int]): GenericData.Array[Integer] = {
    val array = new GenericData.Array[Integer](values.size, arraySchema)
    values.foreach(v => array.add(Integer.valueOf(v)))
    array
  }

  /** Records the order in which elements reach a custom codec. */
  private final class Recorder {
    val seen = ArrayBuffer.empty[Any]
    def encoder: Encoder[Int] = Encoder { v => seen += v; java.lang.Integer.valueOf(v + 1) }
    def decoder: Decoder[Int] = new Decoder[Int] {
      def decode(schema: Schema): Any => Int = { v => seen += v; v.asInstanceOf[Int] + 1 }
    }
  }

  test("List, Seq and Vector encoders give the same Java list class and contents as List.asJava") {
    val listClass = List(1).asJava.getClass
    for (size <- sizes) {
      val values = input(size)
      val expected = values.map(v => Integer.valueOf(v)).asJava
      val outputs = List(
        Encoder[List[Int]].encode(arraySchema)(values),
        Encoder[Seq[Int]].encode(arraySchema)(values.toVector),
        Encoder[Seq[Int]].encode(arraySchema)(values),
        Encoder[Seq[Int]].encode(arraySchema)(LazyList.from(values)),
        Encoder[Vector[Int]].encode(arraySchema)(values.toVector))
      outputs.foreach { output =>
        output.getClass shouldBe listClass
        output shouldBe expected
        output.hashCode shouldBe expected.hashCode
        output.asInstanceOf[java.util.List[Integer]].size shouldBe size
      }
    }
  }

  test("sequence encoders call the element encoder once per element, in order") {
    for (size <- List(0, 1, 33, 100)) {
      val values = input(size).zipWithIndex.map(_ + _)
      for (encodeWith <- List(
        (r: Recorder) => ExplicitEncoders.list(r.encoder).encode(arraySchema)(values),
        (r: Recorder) => ExplicitEncoders.vector(r.encoder).encode(arraySchema)(values.toVector),
        (r: Recorder) => ExplicitEncoders.seq(r.encoder).encode(arraySchema)(values.toVector))) {
        val recorder = new Recorder
        val output = encodeWith(recorder).asInstanceOf[java.util.List[Integer]]
        recorder.seen.toList shouldBe values
        output.asScala.map(_.intValue).toList shouldBe values.map(_ + 1)
      }
    }
  }

  // Short lists, longer lists and indexed sequences are encoded in different ways.
  private val failureSizes = List(2, 3, 4, 5, 16, 17, 18, 33, 100)

  test("sequence encoders stop at the first element failure, at every size") {
    for (size <- failureSizes; failAt <- List(size / 2, size - 1)) {
      val values = List.tabulate(size)(identity)
      val kinds = List[(String, Encoder[Int] => Any)](
        "List" -> (e => ExplicitEncoders.list(e).encode(arraySchema)(values)),
        "Vector" -> (e => ExplicitEncoders.vector(e).encode(arraySchema)(values.toVector)),
        "Seq of a List" -> (e => ExplicitEncoders.seq(e).encode(arraySchema)(values)),
        "Seq of a Vector" -> (e => ExplicitEncoders.seq(e).encode(arraySchema)(values.toVector)))
      for ((kind, encodeWith) <- kinds) withClue(s"$kind of $size, failing at $failAt: ") {
        val seen = ArrayBuffer.empty[Int]
        val failing: Encoder[Int] = Encoder { v =>
          if (v == failAt) throw new IllegalStateException(s"bad $v")
          seen += v
          Integer.valueOf(v)
        }
        intercept[IllegalStateException](encodeWith(failing)).getMessage shouldBe s"bad $failAt"
        seen.toList shouldBe values.take(failAt)
      }
    }
  }

  test("sequence encoders keep read-only results, at every size") {
    for (size <- failureSizes; values = input(size)) {
      val outputs = List(
        Encoder[List[Int]].encode(arraySchema)(values),
        Encoder[Vector[Int]].encode(arraySchema)(values.toVector),
        Encoder[Seq[Int]].encode(arraySchema)(values))
      outputs.map(_.asInstanceOf[java.util.List[Integer]]).foreach { output =>
        intercept[UnsupportedOperationException](output.set(0, 1))
        intercept[UnsupportedOperationException](output.add(1))
        intercept[UnsupportedOperationException](output.clear())
      }
    }
  }

  test("encoding a LazyList keeps the interleaving of element evaluation and encoding") {
    val events = ArrayBuffer.empty[String]
    val values: Seq[Int] = LazyList.from(1).map { i => events += s"element $i"; i }.take(3)
    val encoder: Encoder[Int] = Encoder { v => events += s"encode $v"; Integer.valueOf(v) }
    val output = ExplicitEncoders.seq(encoder).encode(arraySchema)(values)
    output shouldBe List(1, 2, 3).map(Integer.valueOf).asJava
    events.toList shouldBe List("element 1", "encode 1", "element 2", "encode 2", "element 3", "encode 3")
  }

  test("binary streams keep LazyList evaluation interleaved with element encoding") {
    def write(direct: Boolean): (Array[Byte], List[String]) = {
      val events = ArrayBuffer.empty[String]
      var encoded = 0
      val values: Seq[Int] = LazyList.from(1).map { i =>
        events += s"element $i"
        i + encoded
      }.take(3)
      val elementEncoder: Encoder[Int] = Encoder { value =>
        events += s"encode $value"
        encoded += 1
        Integer.valueOf(value)
      }
      val encoder = ExplicitEncoders.seq(elementEncoder)
      val bytes = if (direct) {
        val out = new java.io.ByteArrayOutputStream()
        val stream = AvroOutputStream.binary[Seq[Int]](arraySchema, encoder).to(out).build()
        try stream.write(values) finally stream.close()
        out.toByteArray
      } else DirectEncodeFixtures.genericBytes(encoder, arraySchema, values)
      (bytes, events.toList)
    }

    val (expectedBytes, expectedEvents) = write(direct = false)
    expectedEvents shouldBe List("element 1", "encode 1", "element 2", "encode 3", "element 3", "encode 5")
    val (actualBytes, actualEvents) = write(direct = true)
    actualEvents shouldBe expectedEvents
    actualBytes shouldBe expectedBytes
  }

  test("encoded sequences are serializable snapshots") {
    val values = Vector.tabulate(40)(i => 1000 + i)
    val output = Encoder[Vector[Int]].encode(arraySchema)(values)
    val bytes = new java.io.ByteArrayOutputStream()
    new java.io.ObjectOutputStream(bytes).writeObject(output)
    val copy = new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray)).readObject()
    copy shouldBe output
  }

  test("map encoding keeps the legacy Java map entry order, including hash collisions") {
    // "Aa" and "BB" share a String hash code, so they share a Java bucket.
    val colliding = List("Aa", "BB", "AaAa", "BBBB", "AaBB", "BBAa")
    for (size <- List(0, 1, 4, 5, 12, 13, 100, 2000)) {
      val keys = colliding.take(size) ++ (0 until size).map(i => s"key-$i")
      val value = keys.zipWithIndex.toMap
      val legacy = new java.util.HashMap[String, Any]
      value.foreach { case (k, v) => legacy.put(k, Integer.valueOf(v)) }
      val encoded = Encoder[Map[String, Int]].encode(mapSchema)(value).asInstanceOf[java.util.HashMap[String, Any]]
      encoded.entrySet.asScala.map(e => e.getKey -> e.getValue).toList shouldBe
        legacy.entrySet.asScala.map(e => e.getKey -> e.getValue).toList
    }
  }

  test("map encoding passes every value through the value encoder once") {
    val recorder = new Recorder
    val value = (0 until 50).map(i => s"k$i" -> i).toMap
    val encoded = MapEncoder[Int](recorder.encoder).encode(mapSchema)(value).asInstanceOf[java.util.Map[String, Integer]]
    recorder.seen.toList.map(_.asInstanceOf[Int]).sorted shouldBe (0 until 50).toList
    encoded.asScala.map((k, v) => k -> (v.intValue - 1)).toMap shouldBe value
  }

  test("Java lists, Avro arrays, Lists and arrays decode to every sequence target at every size") {
    val decodeList = Decoder[List[Int]].decode(arraySchema)
    val decodeSeq = Decoder[Seq[Int]].decode(arraySchema)
    val decodeVector = Decoder[Vector[Int]].decode(arraySchema)
    val decodeArray = Decoder[Array[Int]].decode(arraySchema)
    for (size <- sizes) {
      val expected = input(size)
      for (in <- List[Any](javaList(expected), genericArray(expected), expected, expected.toArray, expected.toVector)) {
        decodeList(in) shouldBe expected
        decodeSeq(in) shouldBe expected
        decodeVector(in) shouldBe expected.toVector
        decodeArray(in).toList shouldBe expected
      }
    }
  }

  test("decoded Vectors are well formed at every size") {
    val decodeVector = Decoder[Vector[Int]].decode(arraySchema)
    for (size <- sizes; in <- List[Any](javaList(input(size)), input(size), input(size).toArray)) {
      val decoded = decodeVector(in)
      decoded.length shouldBe size
      (decoded :+ 7).last shouldBe 7
      (7 +: decoded).head shouldBe 7
      if (size > 0) decoded.updated(size - 1, 1).last shouldBe 1
      decoded.reverseIterator.toList shouldBe input(size).reverse
    }
  }

  test("decoding a Java list to a Seq still gives a List, and Scala inputs keep their type") {
    val decodeSeq = Decoder[Seq[Int]].decode(arraySchema)
    decodeSeq(javaList(List(1, 2))) shouldBe a[List[_]]
    decodeSeq(genericArray(List(1, 2))) shouldBe a[List[_]]
    decodeSeq(Vector(1, 2)) shouldBe a[Vector[_]]
    // A LazyList input is still mapped lazily, as before.
    val recorder = new Recorder
    val lazySeq = ExplicitDecoders.seq(recorder.decoder).decode(arraySchema)(LazyList(1, 2, 3))
    lazySeq shouldBe a[LazyList[_]]
    recorder.seen shouldBe empty
    lazySeq.toList shouldBe List(2, 3, 4)
  }

  test("sequence decoders call the element decoder once per element, in input order") {
    for (size <- List(0, 1, 32, 33, 100)) {
      val values = input(size).zipWithIndex.map(_ + _)
      val inputs = List[Any](javaList(values), genericArray(values), values, values.toArray)
      for (in <- inputs) {
        val targets = List[Recorder => Any](
          r => ExplicitDecoders.list(r.decoder).decode(arraySchema)(in),
          r => ExplicitDecoders.seq(r.decoder).decode(arraySchema)(in),
          r => ExplicitDecoders.vector(r.decoder).decode(arraySchema)(in),
          r => ExplicitDecoders.array(r.decoder).decode(arraySchema)(in).toList)
        for (target <- targets) {
          val recorder = new Recorder
          target(recorder).asInstanceOf[Iterable[Int]].toList shouldBe values.map(_ + 1)
          recorder.seen.toList shouldBe values
        }
      }
    }
  }

  test("sequence decoders propagate the first element failure, at every size") {
    // Vectors of up to 32 elements and larger ones are built in different ways.
    for (size <- List(3, 32, 33, 100); failAt <- List(size / 2, size - 1)) {
      val seen = ArrayBuffer.empty[Int]
      val failing = new Decoder[Int] {
        def decode(schema: Schema): Any => Int = { v =>
          val i = v.asInstanceOf[Int]
          if (i >= failAt) throw new IllegalStateException(s"bad $i")
          seen += i
          i
        }
      }
      val values = List.tabulate(size)(identity)
      val targets = List[Any => Any](
        ExplicitDecoders.list(failing).decode(arraySchema), ExplicitDecoders.vector(failing).decode(arraySchema),
        ExplicitDecoders.seq(failing).decode(arraySchema), ExplicitDecoders.array(failing).decode(arraySchema))
      for (in <- List[Any](javaList(values), genericArray(values), values, values.toArray); target <- targets) {
        seen.clear()
        intercept[IllegalStateException](target(in)).getMessage shouldBe s"bad $failAt"
        seen.toList shouldBe values.take(failAt)
      }
    }
  }

  test("decoding never shares storage with the input array or list") {
    val array = Array(1001, 2002, 3003)
    val vector = Decoder[Vector[Int]].decode(arraySchema)(array)
    val decodedArray = Decoder[Array[Int]].decode(arraySchema)(array)
    array(0) = 9
    vector shouldBe Vector(1001, 2002, 3003)
    decodedArray.toList shouldBe List(1001, 2002, 3003)
    decodedArray should not be theSameInstanceAs(array)
  }

  test("Java Sets and wrapped Scala Sets keep their mapping semantics") {
    given Decoder[Int] = new Decoder[Int] {
      def decode(schema: Schema): Any => Int = value => value.asInstanceOf[Int] % 2
    }
    val wrapped: java.util.Collection[Int] = Set(1, 3, 2, 4).asJavaCollection
    Decoder[Vector[Int]].decode(arraySchema)(wrapped).sorted shouldBe Vector(0, 1)
    Decoder[List[Int]].decode(arraySchema)(wrapped).sorted shouldBe List(0, 1)
    Decoder[Seq[Int]].decode(arraySchema)(wrapped).sorted shouldBe List(0, 1)
    Decoder[Array[Int]].decode(arraySchema)(wrapped).sorted.toList shouldBe List(0, 1)
    val javaSet = new java.util.LinkedHashSet[Integer]()
    List(1, 3, 2, 4).foreach(v => javaSet.add(Integer.valueOf(v)))
    Decoder[List[Int]].decode(arraySchema)(javaSet) shouldBe List(1, 1, 0, 0)
  }

  test("decoding Utf8 strings from an Avro array into a List keeps every element") {
    val schema = Schema.createArray(Schema.create(Schema.Type.STRING))
    val array = new GenericData.Array[Utf8](2, schema)
    array.add(new Utf8("a"))
    array.add(new Utf8("b"))
    Decoder[List[String]].decode(schema)(array) shouldBe List("a", "b")
    Decoder[Vector[String]].decode(schema)(array) shouldBe Vector("a", "b")
    Decoder[Array[String]].decode(schema)(array).toList shouldBe List("a", "b")
  }
}

/** Explicit instances, so each test can pass a recording element codec. */
private object ExplicitEncoders {
  def list(e: Encoder[Int]): Encoder[List[Int]] = { given Encoder[Int] = e; Encoder[List[Int]] }
  def vector(e: Encoder[Int]): Encoder[Vector[Int]] = { given Encoder[Int] = e; Encoder[Vector[Int]] }
  def seq(e: Encoder[Int]): Encoder[Seq[Int]] = { given Encoder[Int] = e; Encoder[Seq[Int]] }
}

private object ExplicitDecoders {
  def list(d: Decoder[Int]): Decoder[List[Int]] = { given Decoder[Int] = d; Decoder[List[Int]] }
  def vector(d: Decoder[Int]): Decoder[Vector[Int]] = { given Decoder[Int] = d; Decoder[Vector[Int]] }
  def seq(d: Decoder[Int]): Decoder[Seq[Int]] = { given Decoder[Int] = d; Decoder[Seq[Int]] }
  def array(d: Decoder[Int]): Decoder[Array[Int]] = { given Decoder[Int] = d; Decoder[Array[Int]] }
}
