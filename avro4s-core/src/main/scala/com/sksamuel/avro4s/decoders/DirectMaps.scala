package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Decoder, DirectDecodingFailure, DirectReader, GenericValueReader}
import org.apache.avro.Schema
import org.apache.avro.generic.{GenericData, GenericDatumReader}
import org.apache.avro.io.{Decoder => AvroDecoder}
import org.apache.avro.util.Utf8

/**
  * Direct reading of Avro maps into Scala maps.
  *
  * On the generic path, Avro's fast reader puts the entries into a
  * `new java.util.HashMap()` (mirrors `FastReaderBuilder.MapReader.read` in Avro 1.12.2:
  * no block checks, Utf8 keys unless the map schema asks for Strings),
  * and [[MapDecoder]] adds them to a Scala map builder
  * in that HashMap's iteration order. A Scala map of up to four entries keeps its
  * insertion order, so this order is observable. This reader reproduces it
  * without building the HashMap and its `Utf8` keys. See [[HashMapOrder]].
  *
  * @param valueReader  reads the values
  * @param valueDecoder the decoder that prepared `valueReader`; used only after a failed value
  */
private[decoders] final class MapDirectReader[T](valueReader: DirectReader[T], valueDecoder: Decoder[T], mapSchema: Schema)
  extends DirectReader[Map[String, T]] {

  private val valueType = mapSchema.getValueType

  // Read and decode the values after a failed one. Built at the first failure only, and kept:
  // building them costs far more than using them.
  @transient private lazy val unconverted = new GenericValueReader(valueType)
  // Prepared in a method, and not here: a lazy val that alone reads `valueDecoder` sets it to null
  // afterwards, and a reader that is serialized later would not have it. See GenericFallbackWriter.
  @transient private lazy val decodeUnconverted: Any => T = prepareUnconverted

  // The fast reader reads keys as String with `avro.java.string = String` on the map schema, else as Utf8.
  private val javaStringKeys = GenericData.StringType.String.name == mapSchema.getProp(GenericData.STRING_PROP)

  private def prepareUnconverted: Any => T = valueDecoder.decode(valueType)

  override def read(in: AvroDecoder): Map[String, T] = {
    var count = in.readMapStart()
    var capacity = math.max(1, GenericDatumReader.initialCollectionCapacity(count))
    // Keys at even and values at odd indexes: one array instead of two.
    var entries = new Array[AnyRef](2 * capacity)
    var hashes = new Array[Int](capacity)
    // The first value that fails to convert, and the index of its entry. The values after it
    // are read as generic values, so a malformed map costs one exception, not one per entry.
    var failure: DirectDecodingFailure = null
    var failedEntry = -1
    // Avro's Utf8 key of each entry is read into this one scratch Utf8 per map, for its
    // hash code. It lives only during this call, so no thread or nested map can share it.
    var scratch: Utf8 = null
    var n = 0
    while (count > 0) {
      var i = 0L
      while (i < count) {
        if (n == capacity) {
          capacity *= 2
          entries = java.util.Arrays.copyOf(entries, 2 * capacity)
          hashes = java.util.Arrays.copyOf(hashes, capacity)
        }
        if (javaStringKeys) {
          val key = in.readString()
          entries(2 * n) = key
          hashes(n) = key.hashCode
        } else {
          // The scratch Utf8 holds the key's bytes as Avro's own Utf8 key would, so its
          // hash code is exactly that key's hash code, also for invalid UTF-8.
          if (scratch == null) scratch = new Utf8()
          in.readString(scratch)
          hashes(n) = scratch.hashCode
          // Utf8.toString decodes the bytes, exactly as MapDecoder's `getKey.toString`.
          entries(2 * n) = scratch.toString
        }
        if (failure == null) {
          try entries(2 * n + 1) = valueReader.read(in).asInstanceOf[AnyRef]
          catch {
            case e: DirectDecodingFailure =>
              failure = e
              failedEntry = n
          }
        } else entries(2 * n + 1) = unconverted.read(in).asInstanceOf[AnyRef]
        n += 1
        i += 1
      }
      count = in.mapNext()
    }
    val shortcut = HashMapOrder.order(entries, hashes, n)
    val order = if (shortcut != null) shortcut else HashMapOrder.exactOrder(entries, n, javaStringKeys)
    if (failure != null) convertRest(order, entries, failure, failedEntry)
    build(order, entries)
  }

  /**
    * After a failed value: goes through the entries in HashMap iteration order, like
    * MapDecoder, and converts the generic values that were read after the failure.
    * Throws the first failure in that order, as MapDecoder would throw it.
    * It returns only when a repeated key has overwritten the failed entry.
    */
  private def convertRest(order: Array[Long], entries: Array[AnyRef],
                          failure: DirectDecodingFailure, failedEntry: Int): Unit = DirectReader.guard {
    val decode = decodeUnconverted
    var i = 0
    while (i < order.length) {
      val entry = order(i).toInt
      if (entry == failedEntry) throw failure
      if (entry > failedEntry) entries(2 * entry + 1) = decode(entries(2 * entry + 1)).asInstanceOf[AnyRef]
      i += 1
    }
  }

  /**
    * Adds the entries in HashMap iteration order, like MapDecoder.
    * `order` holds entry indexes in its low 32 bits.
    */
  private def build(order: Array[Long], entries: Array[AnyRef]): Map[String, T] = {
    val size = order.length
    def key(i: Int): String = entries(2 * order(i).toInt).asInstanceOf[String]
    def value(i: Int): T = entries(2 * order(i).toInt + 1).asInstanceOf[T]
    if (size <= 4 && distinctKeys(order, size, entries)) {
      // Map.newBuilder returns exactly these classes, in insertion order, for up to four
      // distinct keys. Building them directly skips the builder, the tuples and the
      // intermediate Map1..Map3 of the builder.
      size match {
        case 0 => Map.empty
        case 1 => new Map.Map1(key(0), value(0))
        case 2 => new Map.Map2(key(0), value(0), key(1), value(1))
        case 3 => new Map.Map3(key(0), value(0), key(1), value(1), key(2), value(2))
        case _ => new Map.Map4(key(0), value(0), key(1), value(1), key(2), value(2), key(3), value(3))
      }
    } else {
      val builder = Map.newBuilder[String, T]
      var i = 0
      while (i < size) {
        builder += key(i) -> value(i)
        i += 1
      }
      builder.result()
    }
  }

  /** Distinct Utf8 keys can still give equal Strings (invalid UTF-8). The builder handles those. */
  private def distinctKeys(order: Array[Long], size: Int, entries: Array[AnyRef]): Boolean = {
    var distinct = true
    var a = 0
    while (distinct && a < size) {
      var b = a + 1
      while (distinct && b < size) {
        if (entries(2 * order(a).toInt) == entries(2 * order(b).toInt)) distinct = false
        b += 1
      }
      a += 1
    }
    distinct
  }
}

