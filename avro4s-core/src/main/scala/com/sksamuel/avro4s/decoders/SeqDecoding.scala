package com.sksamuel.avro4s.decoders

import org.apache.avro.generic.GenericArray

import scala.collection.immutable.{ArraySeq, VectorBuilder}
import scala.collection.mutable.ListBuffer
import scala.reflect.ClassTag

/** Which direct path a sequence decoder may use. */
private[decoders] enum SeqTarget:
  case ListTarget, VectorTarget, Generic

/**
  * Builds decoded Scala collections straight from their input.
  *
  * The generic path maps the input into a temporary collection and then copies
  * it into the target. A Java collection, for example, maps into an ArrayBuffer
  * that grows by doubling. These helpers decode each element once, in input
  * order, straight into the target.
  *
  * Only inputs whose mapped form keeps every element in order use them: Java
  * lists, Scala Lists and arrays. Lazy Scala sequences stay on the generic path,
  * so their elements are still forced and decoded one after the other. A Scala
  * Set or Map maps into a Set or Map, which can merge decoded values, so those
  * inputs stay on the generic path too. No Java List is unwrapped back to a
  * Scala Set by asScala: only the wrapper made by asJavaCollection is, and it
  * is not a java.util.List.
  *
  * The Vector and array helpers read the size first and then exactly that many
  * elements. So they only take inputs with an exact size: Scala Lists, arrays,
  * and the Java lists that `sizeIsExact` accepts. Every other Java list is read
  * through its iterator, on the generic path or in `javaListToList`.
  */
private[decoders] object SeqDecoding:

  /** Vectors up to this size are a single array (Vector1). */
  private val SmallVector = 32

  /**
    * Decodes the input straight into the target collection, or returns null
    * when the input needs the generic path.
    *
    * The target is a constant per decoder, so this is a static call and a
    * branch, not a call through a function value.
    *
    * Scala classes are tested before java.util.List. A failed interface test
    * scans the class's list of interfaces, and Scala collections implement
    * many traits. A class test is a single compare.
    */
  def direct[T](target: SeqTarget, value: Any, decodeT: Any => T): Iterable[T] = target match {
    case SeqTarget.ListTarget => value match {
      // List.map already builds exactly the result. It is what the generic
      // path does too (toList and toSeq of a List return it), minus that
      // path's failed java.util.Collection test.
      case list: List[_] => list.map(decodeT)
      case list: java.util.List[_] => javaListToList(list, decodeT)
      case _ => null
    }
    case SeqTarget.VectorTarget => value match {
      // Vector.map already shares the tree shape. It is what the generic path
      // does too (toVector of a Vector returns it), minus that path's failed
      // java.util.Collection test.
      case vector: Vector[_] => vector.map(decodeT)
      case list: List[_] => listToVector(list, decodeT)
      case array: Array[_] => arrayToVector(array, decodeT)
      case list: java.util.List[_] if sizeIsExact(list) => javaListToVector(list, decodeT)
      case _ => null
    }
    case SeqTarget.Generic => null
  }

  /**
    * True for the Java lists whose `size` may be read before their elements: ArrayList,
    * and the arrays that Avro's readers build. Not every list qualifies. A
    * CopyOnWriteArrayList can change between `size` and `iterator`, and the size of a
    * lazy Scala sequence behind asJava forces all of its elements.
    */
  def sizeIsExact(list: java.util.List[_]): Boolean =
    (list.getClass eq classOf[java.util.ArrayList[_]]) || list.isInstanceOf[GenericArray[_]]

  def javaListToList[T](list: java.util.List[_], decodeT: Any => T): List[T] =
    if (list.isEmpty) Nil
    else {
      val builder = new ListBuffer[T]
      val it = list.iterator()
      while (it.hasNext) builder.addOne(decodeT(it.next()))
      builder.toList
    }

  def javaListToVector[T](list: java.util.List[_], decodeT: Any => T): Vector[T] = {
    val size = list.size
    if (size == 0) Vector.empty
    else {
      val it = list.iterator()
      decodeVector(size, decodeT, it.next())
    }
  }

  def listToVector[T](list: List[_], decodeT: Any => T): Vector[T] =
    if (list.isEmpty) Vector.empty
    else {
      var rest = list
      decodeVector(list.size, decodeT, { val head = rest.head; rest = rest.tail; head })
    }

  def arrayToVector[T](array: Array[_], decodeT: Any => T): Vector[T] =
    if (array.length == 0) Vector.empty
    else {
      // The wrapper reads a primitive array without a type test per element.
      // It is not kept, so the caller's array is only read during this call.
      val values = ArraySeq.unsafeWrapArray(array)
      var i = -1
      decodeVector(values.length, decodeT, { i += 1; values(i) })
    }

  def javaListToArray[T: ClassTag](list: java.util.List[_], decodeT: Any => T): Array[T] = {
    val it = list.iterator()
    decodeArray(list.size, decodeT, it.next())
  }

  def listToArray[T: ClassTag](list: List[_], decodeT: Any => T): Array[T] = {
    var rest = list
    decodeArray(list.size, decodeT, { val head = rest.head; rest = rest.tail; head })
  }

  /** Decodes `size` elements, each read by evaluating `next`, into a Vector. */
  private inline def decodeVector[T](size: Int, decodeT: Any => T, inline next: Any): Vector[T] =
    if (size <= SmallVector) {
      // Vector.from keeps a plain Object array of at most 32 elements as the
      // Vector's only storage, so this array is the result. No copy is made.
      val values = new Array[AnyRef](size)
      var i = 0
      while (i < size) {
        values(i) = decodeT(next).asInstanceOf[AnyRef]
        i += 1
      }
      // The cast only changes the static element type: the array holds T values.
      Vector.from(ArraySeq.unsafeWrapArray(values)).asInstanceOf[Vector[T]]
    } else {
      // The builder hands its 32-element blocks to the Vector without copying.
      val builder = new VectorBuilder[T]
      var i = 0
      while (i < size) {
        builder.addOne(decodeT(next))
        i += 1
      }
      builder.result()
    }

  /** Decodes `size` elements, each read by evaluating `next`, into an array. */
  private inline def decodeArray[T: ClassTag](size: Int, decodeT: Any => T, inline next: Any): Array[T] = {
    val values = new Array[T](size)
    var i = 0
    while (i < size) {
      values(i) = decodeT(next)
      i += 1
    }
    values
  }
