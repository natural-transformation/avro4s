package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.util.concurrent.CopyOnWriteArrayList
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.*

object JavaListDecodingTest {
  /** A list that grows right after a reader took its iterator, as if another thread appended to it. */
  final class GrowsAfterIterator(values: Int*) extends CopyOnWriteArrayList[Integer](values.map(Integer.valueOf).asJava) {
    override def iterator(): java.util.Iterator[Integer] = {
      val snapshot = super.iterator()
      add(Integer.valueOf(99))
      snapshot
    }
  }

  /** A list that shrinks right after a reader asked for its size, as if another thread removed an element. */
  final class ShrinksAfterSize(values: Int*) extends CopyOnWriteArrayList[Integer](values.map(Integer.valueOf).asJava) {
    override def size(): Int = {
      val before = super.size()
      if (before > 0) remove(before - 1)
      before
    }
  }
}

/**
  * The decoders of Vector and Array read the size of a Java list only when it is sure to match
  * the list's iterator. Other Java lists are read through their iterator alone.
  */
class JavaListDecodingTest extends AnyFunSuite with Matchers {
  import JavaListDecodingTest.*

  private val schema = Schema.createArray(Schema.create(Schema.Type.INT))

  private val targets: List[(String, Any => Seq[Int])] = List(
    "List" -> Decoder[List[Int]].decode(schema),
    "Seq" -> Decoder[Seq[Int]].decode(schema),
    "Vector" -> Decoder[Vector[Int]].decode(schema),
    "Array" -> Decoder[Array[Int]].decode(schema).andThen(_.toSeq))

  for ((name, decode) <- targets) {
    test(s"a list that grows during the call decodes to a $name of one of its states") {
      decode(new GrowsAfterIterator(1, 2, 3)).toList shouldBe List(1, 2, 3)
    }

    test(s"a list that shrinks during the call decodes to a $name of one of its states") {
      List(List(1, 2, 3, 4), List(1, 2, 3)) should contain(decode(new ShrinksAfterSize(1, 2, 3, 4)).toList)
    }
  }

  /** Decodes a lazy Scala sequence behind a java.util.List. Returns what happened, in order. */
  private def lazyEvents(failAt: Int, decode: Decoder[Int] => Any => Any): List[String] = {
    val events = ArrayBuffer.empty[String]
    val elements = LazyList.tabulate(3) { i => events += s"element $i"; i }
    val decoder = new Decoder[Int] {
      def decode(schema: Schema): Any => Int = { value =>
        events += s"decode $value"
        if (value == failAt) throw new IllegalStateException("bad")
        value.asInstanceOf[Int]
      }
    }
    try decode(decoder)(elements.asJava) catch { case _: IllegalStateException => () }
    events.toList
  }

  private val lazyTargets: List[(String, Decoder[Int] => Any => Any)] = List(
    "List" -> { d => { given Decoder[Int] = d; Decoder[List[Int]].decode(schema) } },
    "Seq" -> { d => { given Decoder[Int] = d; Decoder[Seq[Int]].decode(schema) } },
    "Vector" -> { d => { given Decoder[Int] = d; Decoder[Vector[Int]].decode(schema) } },
    "Array" -> { d => { given Decoder[Int] = d; Decoder[Array[Int]].decode(schema) } })

  for ((name, decode) <- lazyTargets)
    test(s"a lazy Scala sequence behind a Java list is forced element by element for a $name") {
      lazyEvents(-1, decode) shouldBe List("element 0", "decode 0", "element 1", "decode 1", "element 2", "decode 2")
      lazyEvents(0, decode) shouldBe List("element 0", "decode 0")
    }
}
