package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder, GenericFallbackWriter, NamedDirectWriter, ScratchEncoder}
import org.apache.avro.Schema
import org.apache.avro.io.{Encoder => AvroEncoder}

import scala.collection.immutable.{HashMap, ListMap, TreeSeqMap, VectorMap}

/**
  * Writes a List or Vector as an ARRAY, following the generic writer's protocol:
  * `writeArrayStart`, `setItemCount`, `startItem` before each element, `writeArrayEnd`.
  * The generic value is a `java.util.List` of the mapped elements, in the same order.
  * Sets never get here: they keep the generic path (see `CollectionEncoders`).
  */
private[avro4s] final class SeqDirectWriter[T, C <: Iterable[T]](element: DirectWriter[T])
  extends NamedDirectWriter[C]("array") {

  override def write(value: C, out: AvroEncoder): Unit = value match {
    case list: List[?] =>
      start(list.length, out)
      // Walk the list without an iterator.
      var rest: List[?] = list
      while (rest.nonEmpty) {
        out.startItem()
        element.write(rest.head.asInstanceOf[T], out)
        rest = rest.tail
      }
      out.writeArrayEnd()
    case seq: IndexedSeq[?] =>
      val size = seq.length
      start(size, out)
      var i = 0
      while (i < size) {
        out.startItem()
        element.write(seq(i).asInstanceOf[T], out)
        i += 1
      }
      out.writeArrayEnd()
    case null => throw new NullPointerException()
  }

  private def start(size: Int, out: AvroEncoder): Unit = {
    out.writeArrayStart()
    out.setItemCount(size)
  }
}

private[encoders] object ArrayDirectWriter {
  inline def writeArray(size: Int, out: AvroEncoder)(inline writeItem: Int => Unit): Unit = {
    out.writeArrayStart()
    out.setItemCount(size)
    var i = 0
    while (i < size) {
      out.startItem()
      writeItem(i)
      i += 1
    }
    out.writeArrayEnd()
  }
}

/** Writes an Array as an ARRAY, element by element, as the generic list of mapped elements. */
private[avro4s] final class ArrayDirectWriter[T](element: DirectWriter[T]) extends NamedDirectWriter[Array[T]]("array") {
  override def write(value: Array[T], out: AvroEncoder): Unit =
    // Boxes elements of primitive arrays, as the generic Array.map does.
    ArrayDirectWriter.writeArray(value.length, out)(i => element.write(value(i), out))
}

private[encoders] object FloatArrayWriter extends NamedDirectWriter[Array[Float]]("array") {
  override def write(value: Array[Float], out: AvroEncoder): Unit = out match {
    case scratch: ScratchEncoder if value.length >= 8 => scratch.reserveArrayBlock(value.length, 4).asFloatBuffer().put(value)
    case _ => ArrayDirectWriter.writeArray(value.length, out)(i => out.writeFloat(value(i)))
  }
}

private[encoders] object DoubleArrayWriter extends NamedDirectWriter[Array[Double]]("array") {
  override def write(value: Array[Double], out: AvroEncoder): Unit = out match {
    case scratch: ScratchEncoder if value.length >= 8 => scratch.reserveArrayBlock(value.length, 8).asDoubleBuffer().put(value)
    case _ => ArrayDirectWriter.writeArray(value.length, out)(i => out.writeDouble(value(i)))
  }
}

/**
  * Writes a Map[String, T] as a MAP.
  *
  * The bytes must keep the generic path's entry order: the iteration order of the
  * `java.util.HashMap` that `MapEncoder` fills in the Scala map's iteration order. The
  * order depends only on the keys and the insertion order, not on the values.
  *
  *  - Up to [[HashMapOrder.SmallMap]] entries the order is computed from the keys'
  *    hashes, without building the HashMap. See [[HashMapOrder]], which also checks once
  *    per JVM that this gives the real HashMap's order. When it does not, every map takes
  *    the second way.
  *  - Larger maps fill a real HashMap with the unconverted values and write its entries.
  *
  * A null key fails inside Avro's generic writer, so such maps keep the generic
  * path. Its fallback is built on first use only, as null keys are rare.
  */
private[avro4s] final class MapDirectWriter[T](owner: Encoder[Map[String, T]], schema: Schema, valueWriter: DirectWriter[T])
  extends NamedDirectWriter[Map[String, T]]("map") {

  // Built by a method, see GenericFallbackWriter.
  @transient private lazy val fallback = newFallback
  private def newFallback = new GenericFallbackWriter(owner, schema)

  override def write(value: Map[String, T], out: AvroEncoder): Unit =
    writeWith(value, out, HashMapOrder.Check.emulationHolds)

  /** Writes with the emulated order when `emulate` allows it. Tests force either way. */
  private[avro4s] def writeWith(value: Map[String, T], out: AvroEncoder, emulate: Boolean): Unit =
    value match {
      case _: (HashMap[?, ?] | Map.Map1[?, ?] | Map.Map2[?, ?] | Map.Map3[?, ?] | Map.Map4[?, ?] |
               ListMap[?, ?] | VectorMap[?, ?] | TreeSeqMap[?, ?]) =>
        val size = value.size
        if (emulate && size <= HashMapOrder.SmallMap) writeSmall(value, size, out)
        else writeLarge(value, out)
      case _ if value eq Map.empty => writeSmall(value, 0, out)
      // A custom ordering can distinguish keys that String.equals merges.
      // The generic path encodes every value in source order before writing
      // the surviving entries and their actual count.
      case _ => fallback.write(value, out)
    }

  private def writeSmall(value: Map[String, T], size: Int, out: AvroEncoder): Unit = {
    // Takes the keys and values in the Scala map's iteration order. The stream lends its
    // collector, so this allocates nothing on a stream.
    val entries = MapEntries.acquire(out, size)
    try {
      value match {
        // Map1 to Map4 do not override foreachEntry: it walks their iterator, which builds a
        // tuple per entry. Their key iterator gives the same order with one object for the
        // whole map, and their apply finds a value by comparing keys, allocating nothing.
        case _: (Map.Map1[?, ?] | Map.Map2[?, ?] | Map.Map3[?, ?] | Map.Map4[?, ?]) =>
          val keys = value.keysIterator
          while (keys.hasNext) {
            val key = keys.next()
            entries(key, value(key))
          }
        case _ => value.foreachEntry(entries)
      }
      if (entries.hasNullKey) fallback.write(value, out)
      else {
        // The collector holds the entries in the order to write.
        start(size, out)
        var i = 0
        while (i < size) {
          writeEntry(entries.key(i), entries.value(i), out)
          i += 1
        }
        out.writeMapEnd()
      }
    } finally entries.release()
  }

  private def writeLarge(value: Map[String, T], out: AvroEncoder): Unit = {
    val map = new java.util.HashMap[String, T]
    value.foreachEntry((k, v) => map.put(k, v))
    if (map.containsKey(null)) fallback.write(value, out)
    else {
      start(map.size(), out)
      val it = map.entrySet.iterator
      while (it.hasNext) {
        val entry = it.next()
        writeEntry(entry.getKey, entry.getValue, out)
      }
      out.writeMapEnd()
    }
  }

  private def start(size: Int, out: AvroEncoder): Unit = {
    out.writeMapStart()
    out.setItemCount(size)
  }

  // The generic writer writes a key with writeString(key.toString), a String here.
  private def writeEntry(key: String, entryValue: T, out: AvroEncoder): Unit = {
    out.startItem()
    out.writeString(key)
    valueWriter.write(entryValue, out)
  }
}
