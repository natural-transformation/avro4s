package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.RecordDecoder
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer
import scala.collection.mutable.ListBuffer
import scala.deriving.Mirror

object RecordMirrorTest {
  // Classes with a mirror that the compiler generated.
  case class Plain(a: Int, b: String)
  case class Generic[A](first: A, second: Int)
  enum Shape {
    case Circle(radius: Double)
    case Dot
  }

  /** A plain class with a hand-written mirror, which takes the tuple apart. */
  final class Point(val x: Int, val y: Int) {
    override def equals(other: Any): Boolean = other match {
      case that: Point => that.x == x && that.y == y
      case _ => false
    }
    override def hashCode: Int = 31 * x + y
    override def toString: String = s"Point($x,$y)"
  }
  object Point {
    given mirror: (Mirror.ProductOf[Point] {
      type MirroredLabel = "Point"
      type MirroredElemLabels = ("x", "y")
      type MirroredElemTypes = (Int, Int)
    }) = new Mirror.Product {
      type MirroredType = Point
      type MirroredMonoType = Point
      type MirroredLabel = "Point"
      type MirroredElemLabels = ("x", "y")
      type MirroredElemTypes = (Int, Int)
      def fromProduct(p: Product): Point = p match {
        case (x: Int, y: Int) => new Point(x, y)
      }
    }
  }

  /** A case class whose companion has its own fromProduct. The compiler then generates none. */
  case class Money(amount: Long, currency: String)
  object Money {
    def fromProduct(p: Product): Money = p match {
      case (amount: Long, currency: String) => new Money(amount, currency.toUpperCase)
    }
  }

  /** A hand-written mirror that checks the elements before it uses them, the last one first. */
  final class Range(val low: Int, val high: Int) {
    override def equals(other: Any): Boolean = other match {
      case that: Range => that.low == low && that.high == high
      case _ => false
    }
    override def hashCode: Int = 31 * low + high
    override def toString: String = s"Range($low,$high)"
  }
  object Range {
    given mirror: (Mirror.ProductOf[Range] {
      type MirroredLabel = "Range"
      type MirroredElemLabels = ("low", "high")
      type MirroredElemTypes = (Int, Int)
    }) = new Mirror.Product {
      type MirroredType = Range
      type MirroredMonoType = Range
      type MirroredLabel = "Range"
      type MirroredElemLabels = ("low", "high")
      type MirroredElemTypes = (Int, Int)
      def fromProduct(p: Product): Range = {
        require(p.productElement(1).asInstanceOf[Int] >= p.productElement(0).asInstanceOf[Int])
        new Range(p.productElement(0).asInstanceOf[Int], p.productElement(1).asInstanceOf[Int])
      }
    }
  }

  /** A hand-written mirror that reads its only element twice. */
  final class Blob(val payload: Array[Byte])
  object Blob {
    given mirror: (Mirror.ProductOf[Blob] {
      type MirroredLabel = "Blob"
      type MirroredElemLabels = "payload" *: EmptyTuple
      type MirroredElemTypes = Array[Byte] *: EmptyTuple
    }) = new Mirror.Product {
      type MirroredType = Blob
      type MirroredMonoType = Blob
      type MirroredLabel = "Blob"
      type MirroredElemLabels = "payload" *: EmptyTuple
      type MirroredElemTypes = Array[Byte] *: EmptyTuple
      def fromProduct(p: Product): Blob = {
        require(p.productElement(0).asInstanceOf[Array[Byte]].length <= 1024)
        new Blob(p.productElement(0).asInstanceOf[Array[Byte]])
      }
    }
  }

  /** Records which raw values it saw, in order. */
  final class SeenIntDecoder extends Decoder[Int] {
    val seen: ListBuffer[Any] = ListBuffer.empty
    def decode(schema: Schema): Any => Int = { value =>
      seen += value
      value.asInstanceOf[Int]
    }
  }
}

/**
  * A record decoder may hand a `fromProduct` that the compiler generated a product that reads
  * each field on demand, once. A hand-written `fromProduct` may read it in any other way, so
  * it must get a real tuple of decoded values.
  */
class RecordMirrorTest extends AnyFunSuite with Matchers {
  import RecordMirrorTest.*
  import DirectDecodeSupport.{binaryOf, recordOf}

  private def constructsThroughMirror(decoder: Decoder[?]): Boolean =
    decoder.asInstanceOf[RecordDecoder[?]].constructsThroughMirror

  private def readAll[T](decoder: Decoder[T], schema: Schema, values: Any*): List[T] =
    AvroInputStream.binary[T](using decoder).from(binaryOf(schema, values*)).build(schema, schema).iterator.toList

  test("decoders use the mirrors that the compiler generated") {
    constructsThroughMirror(Decoder[Plain]) shouldBe true
    constructsThroughMirror(Decoder[Generic[Int]]) shouldBe true
    constructsThroughMirror(Decoder[Shape.Circle]) shouldBe true
  }

  test("decoders use the mirrors of tuples and of Scala 2 case classes") {
    constructsThroughMirror(Decoder[(Int, String)]) shouldBe true
    constructsThroughMirror(Decoder[scala.util.Success[Int]]) shouldBe true
  }

  test("decoders do not use hand-written mirrors") {
    constructsThroughMirror(Decoder[Point]) shouldBe false
    constructsThroughMirror(Decoder[Money]) shouldBe false
    constructsThroughMirror(Decoder[Range]) shouldBe false
  }

  test("a hand-written mirror that takes the tuple apart") {
    val schema = SchemaBuilder.record("Point").fields().requiredInt("x").requiredInt("y").endRecord()
    val decoder = Decoder[Point]
    val record = recordOf(schema, "x" -> 3, "y" -> 4)
    decoder.decode(schema)(record) shouldBe new Point(3, 4)
    readAll(decoder, schema, record, record) shouldBe List(new Point(3, 4), new Point(3, 4))
  }

  test("a case class whose companion has its own fromProduct") {
    val schema = SchemaBuilder.record("Money").fields().requiredLong("amount").requiredString("currency").endRecord()
    val decoder = Decoder[Money]
    val record = recordOf(schema, "amount" -> 1250L, "currency" -> "eur")
    decoder.decode(schema)(record) shouldBe Money(1250L, "EUR")
    readAll(decoder, schema, record, record) shouldBe List(Money(1250L, "EUR"), Money(1250L, "EUR"))
  }

  test("a hand-written mirror that reads its elements twice and in another order") {
    given recorder: SeenIntDecoder = new SeenIntDecoder
    val schema = SchemaBuilder.record("Range").fields().requiredInt("low").requiredInt("high").endRecord()
    val decoder = Decoder[Range]
    val record = recordOf(schema, "low" -> 1, "high" -> 2)
    decoder.decode(schema)(record) shouldBe new Range(1, 2)
    // Each field is decoded once, in field order.
    recorder.seen.toList shouldBe List(1, 2)
    readAll(decoder, schema, record, recordOf(schema, "low" -> 3, "high" -> 4)) shouldBe List(new Range(1, 2), new Range(3, 4))
  }

  test("a hand-written mirror that reads a buffer twice still gets its bytes") {
    val schema = SchemaBuilder.record("Blob").fields().requiredBytes("payload").endRecord()
    val decoder = Decoder[Blob]
    // Decoding a read-only buffer moves its position, so it can be decoded only once.
    val record = recordOf(schema, "payload" -> ByteBuffer.wrap(Array[Byte](1, 2, 3)).asReadOnlyBuffer())
    decoder.decode(schema)(record).payload.toList shouldBe List[Byte](1, 2, 3)
  }
}
