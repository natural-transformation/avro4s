package com.sksamuel.avro4s.decoders

import org.apache.avro.util.Utf8

/**
  * Computes the iteration order of a `new java.util.HashMap()` (JDK 21; default capacity 16,
  * load factor 0.75) after its keys were put in a given order, without building it.
  *
  * How HashMap orders entries, as long as no bin becomes a tree:
  *  - the table capacity doubles from 16 whenever the size exceeds 3/4 of it;
  *  - an entry lives in bin `spread(hash) & (capacity - 1)`, `spread(h) = h ^ (h >>> 16)`;
  *  - iteration walks the bins in index order, and each bin in insertion order
  *    (a resize splits a bin and keeps the relative order of its entries).
  * So the order is a stable sort of the entries by their bin in the final table.
  *
  * A bin of nine entries makes HashMap resize early or turn the bin into a tree,
  * and a repeated key keeps its first position. In those rare cases [[order]]
  * returns null and the caller uses [[exactOrder]], which builds a real HashMap.
  */
private[decoders] object HashMapOrder {

  /** HashMap treeifies (or resizes) when a bin reaches this many entries. */
  private final val UnsafeBinSize = 9

  /**
    * `entries` holds the keys (Strings) at even indexes, see MapDirectReader.
    * Returns the entry indexes in iteration order, in the low 32 bits of each element,
    * or null when the shortcut is not exact (see above).
    */
  def order(entries: Array[AnyRef], hashes: Array[Int], n: Int): Array[Long] = {
    var capacity = 16
    while (n > capacity / 4 * 3) capacity *= 2
    if (n >= UnsafeBinSize && hasLargeBin(hashes, n, capacity)) null
    else {
      val sorted = new Array[Long](n)
      var i = 0
      while (i < n) {
        sorted(i) = (bin(hashes(i), capacity).toLong << 32) | i
        i += 1
      }
      // The index in the low bits makes the sort stable.
      java.util.Arrays.sort(sorted)
      if (hasRepeatedKey(sorted, entries, hashes, n)) null else sorted
    }
  }

  /** The order of a real HashMap with the same keys. Used only in the rare cases above. */
  def exactOrder(entries: Array[AnyRef], n: Int, javaStringKeys: Boolean): Array[Long] = {
    val map = new java.util.HashMap[AnyRef, Integer]()
    var i = 0
    while (i < n) {
      // A repeated key keeps its first position and takes the last value, as on the generic path.
      // Utf8 keys are re-encoded from the String. This is exact for valid UTF-8 keys.
      val key = entries(2 * i).asInstanceOf[String]
      map.put(if (javaStringKeys) key else new Utf8(key), Integer.valueOf(i))
      i += 1
    }
    val result = new Array[Long](map.size)
    val indexes = map.values.iterator
    var j = 0
    while (indexes.hasNext) {
      result(j) = indexes.next().longValue
      j += 1
    }
    result
  }

  private def bin(hash: Int, capacity: Int): Int = (hash ^ (hash >>> 16)) & (capacity - 1)

  /**
    * True when some bin holds UnsafeBinSize entries at any table size the map goes
    * through. While the capacity is c, the table holds at most 3/4 c + 1 entries:
    * the entry that triggers the resize is placed before the resize.
    */
  private def hasLargeBin(hashes: Array[Int], n: Int, finalCapacity: Int): Boolean = {
    var capacity = 16
    var large = false
    while (!large && capacity <= finalCapacity) {
      val counts = new Array[Int](capacity)
      val present = math.min(n, capacity / 4 * 3 + 1)
      var i = 0
      while (!large && i < present) {
        val b = bin(hashes(i), capacity)
        counts(b) += 1
        if (counts(b) >= UnsafeBinSize) large = true
        i += 1
      }
      capacity *= 2
    }
    large
  }

  /** Equal keys have equal hashes, so they sit in the same bin, which is one run of `sorted`. */
  private def hasRepeatedKey(sorted: Array[Long], entries: Array[AnyRef], hashes: Array[Int], n: Int): Boolean = {
    var repeated = false
    var start = 0
    while (!repeated && start < n) {
      val runBin = sorted(start) >>> 32
      var end = start + 1
      while (end < n && (sorted(end) >>> 32) == runBin) end += 1
      var a = start
      while (!repeated && a < end) {
        val ia = sorted(a).toInt
        var b = a + 1
        while (!repeated && b < end) {
          val ib = sorted(b).toInt
          if (hashes(ia) == hashes(ib) && entries(2 * ia) == entries(2 * ib)) repeated = true
          b += 1
        }
        a += 1
      }
      start = end
    }
    repeated
  }
}
