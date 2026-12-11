package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.ScratchEncoder
import org.apache.avro.io.{Encoder => AvroEncoder}

/**
  * The entry order of a small `java.util.HashMap[String, _]`, computed without one.
  *
  * The generic path writes a map's entries in the iteration order of the HashMap that
  * `MapEncoder` fills. A HashMap created with the default capacity has a table of 16
  * buckets. It resizes only above 12 entries, and it turns a bucket into a tree only
  * when the bucket gets a 9th entry. So up to [[SmallMap]] entries its iteration order
  * is: by bucket index `(h ^ (h >>> 16)) & 15` of the key's hash, and within a bucket by
  * insertion order.
  *
  * That layout is an implementation detail of the JDK. [[Check]] therefore compares
  * this order with a real HashMap once per JVM, on a fixed set of key sets that includes
  * colliding keys and full buckets. When any of them differs, every map uses a real
  * HashMap, which is always correct.
  */
private[avro4s] object HashMapOrder {

  /** The largest map whose order is computed without a HashMap. */
  val SmallMap: Int = 8

  /** The number of buckets of a HashMap with the default capacity. */
  val Buckets: Int = 16

  /** The bucket of a key in a java.util.HashMap with a table of 16 buckets. */
  def bucketOf(key: String): Int = {
    val h = key.hashCode
    (h ^ (h >>> 16)) & (Buckets - 1)
  }

  /** The keys in the order the emulation writes them: the order a [[MapEntries]] gives them. */
  def emulatedOrder(keys: Array[String]): Array[String] = {
    val entries = new MapEntries(keys.length)
    keys.foreach(key => entries(key, null))
    Array.tabulate(keys.length)(entries.key)
  }

  /** The keys in the iteration order of a HashMap filled in the given order. */
  def hashMapOrder(keys: Array[String]): Array[String] = {
    val map = new java.util.HashMap[String, String]
    keys.foreach(key => map.put(key, key))
    map.keySet.toArray(new Array[String](0))
  }

  /** True when `order` gives the real HashMap order for every sample key set. */
  def agreesWithHashMap(order: Array[String] => Array[String]): Boolean =
    sampleKeySets.forall(keys => order(keys).sameElements(hashMapOrder(keys)))

  /**
    * Key sets of 0 to [[SmallMap]] keys: plain keys, keys that share a bucket with
    * different hashes, keys with equal hashes ("Aa" and "BB" have the same hashCode, and
    * so do all strings made of them), a full bucket of 8, and mixed orders.
    */
  def sampleKeySets: Seq[Array[String]] = {
    val plain = (0 until 64).map(i => s"key-$i")
    val windows = for (size <- 0 to SmallMap; start <- 0 until 8) yield plain.slice(start * 7, start * 7 + size).toArray
    val sameHash = (for (a <- Seq("Aa", "BB"); b <- Seq("Aa", "BB"); c <- Seq("Aa", "BB")) yield a + b + c).toArray
    // The first SmallMap keys that fall into bucket 0, found among more plain keys.
    val sameBucket = Iterator.from(0).map(i => s"key-$i").filter(bucketOf(_) == 0).take(SmallMap).toArray
    val mixed = Array("channel", "campaign", "locale", "Aa", "BB", sameBucket(0), sameBucket(1), "")
    windows ++ Seq(sameHash, sameHash.reverse, sameBucket, sameBucket.reverse, mixed, mixed.reverse)
  }

  /**
    * The check, run once per JVM: the JVM initialises this object on its first use only,
    * thread-safely. After that the result is a plain field read.
    */
  object Check {
    val emulationHolds: Boolean = agreesWithHashMap(emulatedOrder)
  }
}

/**
  * Collects the keys and values of a small map in iteration order, and sorts them into
  * the order of a HashMap: by bucket, and within a bucket in the order they came.
  *
  * A stream lends one collector through its [[ScratchEncoder]], so writing a small map
  * allocates nothing on a stream once the collector exists. The collector is reused, so
  * it is marked while in use. A nested map, or a writer that is not on a stream, gets a
  * fresh one. Its array fits the map it collects and only grows, up to
  * [[HashMapOrder.SmallMap]] entries, so a stream that writes one message pays only
  * for the size it needs.
  */
private[avro4s] final class MapEntries(size: Int) extends ((String, Any) => Unit) {
  private var pairs = new Array[AnyRef](size * 2)
  private var count = 0
  private[encoders] var inUse = false
  var hasNullKey = false

  /** Makes room for a map of `size` entries. Only called while no entries are held. */
  private[encoders] def reserve(size: Int): Unit =
    if (pairs.length < size * 2) pairs = new Array[AnyRef](size * 2)

  // An insertion sort: the entry goes after every entry with the same or a lower bucket,
  // so the entries of one bucket keep their order. For so few entries this is as fast as
  // filling a HashMap. A String caches its hash code, so asking for a bucket again is cheap.
  override def apply(key: String, value: Any): Unit =
    // A map with a null key is written by the generic path, not from here.
    if (key == null) hasNullKey = true
    else {
      val bucket = HashMapOrder.bucketOf(key)
      var i = count
      while (i > 0 && HashMapOrder.bucketOf(this.key(i - 1)) > bucket) {
        pairs(i * 2) = pairs(i * 2 - 2)
        pairs(i * 2 + 1) = pairs(i * 2 - 1)
        i -= 1
      }
      pairs(i * 2) = key
      pairs(i * 2 + 1) = value.asInstanceOf[AnyRef]
      count += 1
    }

  def key(i: Int): String = pairs(i * 2).asInstanceOf[String]

  def value[T](i: Int): T = pairs(i * 2 + 1).asInstanceOf[T]

  /** Clears the references, so the stream does not keep the last map's values alive. */
  def release(): Unit = {
    java.util.Arrays.fill(pairs, 0, count * 2, null)
    count = 0
    hasNullKey = false
    inUse = false
  }
}

private[avro4s] object MapEntries {

  /** The stream's collector when it is free, else a fresh one, with room for `size` entries. */
  def acquire(out: AvroEncoder, size: Int): MapEntries = {
    val entries = out match {
      case scratch: ScratchEncoder =>
        val lent = scratch.mapEntries
        if (lent == null) {
          scratch.mapEntries = new MapEntries(size)
          scratch.mapEntries
        } else if (lent.inUse) new MapEntries(size)
        else {
          lent.reserve(size)
          lent
        }
      case _ => new MapEntries(size)
    }
    entries.inUse = true
    entries
  }
}
