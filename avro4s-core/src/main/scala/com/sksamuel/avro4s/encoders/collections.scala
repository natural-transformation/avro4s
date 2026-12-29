package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder, GenericFallbackWriter}
import org.apache.avro.Schema

import scala.collection.immutable.{ArraySeq, HashMap}
import scala.jdk.CollectionConverters._
import scala.reflect.ClassTag

trait CollectionEncoders:

  private def iterableEncoder[T, C[X] <: Iterable[X]](encoder: Encoder[T]): Encoder[C[T]] = new Encoder[C[T]] {
    override def encode(schema: Schema): C[T] => AnyRef = {
      require(schema.getType == Schema.Type.ARRAY)
      val elementEncoder = encoder.encode(schema.getElementType)
      { t => t.map(elementEncoder.apply).toList.asJava }
    }
    // Sets keep the generic path: Set.map merges elements whose encoded values are
    // equal, and the mapped set iterates in the order of their hashes. Only the
    // generic values give both. Preparing it here gives encode's errors at once.
    override def directWriter(schema: Schema): DirectWriter[C[T]] = new GenericFallbackWriter(this, schema)
  }

  // Lists and indexed sequences keep every element in iteration order, so they
  // can be encoded straight into one array. Sets stay on iterableEncoder: Set.map merges
  // elements whose encoded values are equal, and that behaviour is kept.
  private def seqEncoder[T, C[X] <: Seq[X]](encoder: Encoder[T], strict: Boolean): Encoder[C[T]] = new Encoder[C[T]] {
    override def encode(schema: Schema): C[T] => AnyRef = {
      require(schema.getType == Schema.Type.ARRAY)
      val elementEncoder = encoder.encode(schema.getElementType)
      { t => SeqEncoding.encode(t, elementEncoder) }
    }
    // A Seq may be lazy. Counting it for the Avro block would force all elements
    // before encoding the first. Choose the path before preparing any child codec.
    override def directWriter(schema: Schema): DirectWriter[C[T]] = {
      require(schema.getType == Schema.Type.ARRAY)
      if (strict) new SeqDirectWriter[T, C[T]](encoder.directWriter(schema.getElementType))
      else super.directWriter(schema)
    }
  }

  given[T](using encoder: Encoder[T], tag: ClassTag[T]): Encoder[Array[T]] = new Encoder[Array[T]] {
    override def encode(schema: Schema): Array[T] => AnyRef = {
      require(schema.getType == Schema.Type.ARRAY)
      val elementEncoder = encoder.encode(schema.getElementType)
      { t =>
        // Avoid a mapped empty array and its ArraySeq wrapper for empty inputs.
        if (t.isEmpty) List.empty[AnyRef].asJava
        // Array.map specializes element access for primitive arrays. Reuse its
        // fresh result directly instead of adding an intermediate List.
        else ArraySeq.unsafeWrapArray(t.map(elementEncoder)).asJava
      }
    }

    override def directWriter(schema: Schema): DirectWriter[Array[T]] = {
      require(schema.getType == Schema.Type.ARRAY)
      val element = schema.getElementType
      // Java serialization copies the BoxEncoder, but preserves its singleton boxing
      // function. A different function can transform values even for the same branch.
      val box = if (encoder.isInstanceOf[BoxEncoder[?]]) encoder.encode(element) else null
      if ((box eq PrimitiveBoxes.FloatBox) && (tag eq ClassTag.Float) && element.getType == Schema.Type.FLOAT)
        FloatArrayWriter.asInstanceOf[DirectWriter[Array[T]]]
      else if ((box eq PrimitiveBoxes.DoubleBox) && (tag eq ClassTag.Double) && element.getType == Schema.Type.DOUBLE)
        DoubleArrayWriter.asInstanceOf[DirectWriter[Array[T]]]
      else new ArrayDirectWriter[T](encoder.directWriter(element))
    }
  }

  given[T](using encoder: Encoder[T]): Encoder[List[T]] = seqEncoder(encoder, strict = true)
  given[T](using encoder: Encoder[T]): Encoder[Seq[T]] = seqEncoder(encoder, strict = false)
  given[T](using encoder: Encoder[T]): Encoder[Set[T]] = iterableEncoder(encoder)
  given[T](using encoder: Encoder[T]): Encoder[Vector[T]] = seqEncoder(encoder, strict = true)

  given mapEncoder[T](using encoder: Encoder[T]): Encoder[Map[String, T]] = new MapEncoder[T](encoder)

/** Encodes a Scala sequence into a fresh, read-only Java list. */
private object SeqEncoding:

  // One exact-size array replaces the mapped List (one 24-byte cell per
  // element) that the generic path builds. Each element is encoded once, in
  // iteration order, so the encoder sees the same calls as with Seq.map.
  // The array is new and never escapes, so the read-only wrapper is a
  // snapshot of the input. It is the same wrapper class List.asJava gives.

  def encode[T](values: Seq[T], elementEncoder: T => AnyRef): java.util.List[AnyRef] = values match {
    case list: List[T] => encodeList(list, elementEncoder)
    // A Seq[T] that is an IndexedSeq is an IndexedSeq[T], which the compiler cannot prove.
    case indexed: IndexedSeq[T @unchecked] => encodeIndexed(indexed, elementEncoder)
    // Other sequences (a LazyList, for example) may compute their elements
    // while they are read. Keep the original interleaving for them.
    case _ => values.map(elementEncoder).toList.asJava
  }

  // Sequences of 2 to 4 elements keep the original map-then-toList path. The
  // array path measured about 3 ns slower at 2 and 3 elements (+17% to +50%)
  // and saves only 8 to 32 bytes there. It is faster from 8 elements on.
  private val TinySeq = 4

  // Lists of up to one more than this length (17 elements) are counted first and encoded
  // into an exact array. See encodeLongerList.
  private val ShortList = 16

  private def encodeList[T](list: List[T], elementEncoder: T => AnyRef): java.util.List[AnyRef] =
    if (list.isEmpty) List.empty[AnyRef].asJava
    // The same single cons cell as List.map, without the counting walk below
    // (measured 3.9 ns instead of 5.3-5.8 ns with the walk).
    else if (list.tail.isEmpty) (elementEncoder(list.head) :: Nil).asJava
    else encodeLongerList(list, elementEncoder)

  private def encodeLongerList[T](list: List[T], elementEncoder: T => AnyRef): java.util.List[AnyRef] = {
    // A List does not know its length, and counting a long list is a second
    // walk over every cell. That walk measured 10-20% slower than List.map at
    // 128 and 1024 elements. So only short lists are counted (at most 17
    // cells). A longer list is encoded in one walk into an array that
    // doubles when full and is trimmed once at the end. The arrays still
    // take less than the 24 B cons cell per element of List.map.
    var counted = 0
    var probe = list
    while (counted <= ShortList && probe.nonEmpty) {
      counted += 1
      probe = probe.tail
    }
    // 2 to 4 elements: List.map, exactly the original path.
    if (probe.isEmpty && counted <= TinySeq) list.map(elementEncoder).asJava
    else {
      var encoded = new Array[AnyRef](if (probe.isEmpty) counted else 2 * ShortList)
      var rest = list
      var i = 0
      while (rest.nonEmpty) {
        if (i == encoded.length) encoded = java.util.Arrays.copyOf(encoded, 2 * i)
        encoded(i) = elementEncoder(rest.head)
        rest = rest.tail
        i += 1
      }
      if (i != encoded.length) encoded = java.util.Arrays.copyOf(encoded, i)
      new ArraySeq.ofRef(encoded).asJava
    }
  }

  private def encodeIndexed[T](values: IndexedSeq[T], elementEncoder: T => AnyRef): java.util.List[AnyRef] = {
    val size = values.length
    if (size == 0) List.empty[AnyRef].asJava
    // One cons cell (24 B) is smaller than mapping into a one-element Vector
    // and then a List, and smaller than a one-element array plus its wrapper.
    else if (size == 1) (elementEncoder(values.head) :: Nil).asJava
    else if (size <= TinySeq) values.map(elementEncoder).toList.asJava
    else {
      // copyToArray first copies the element references. A Vector copies whole
      // 32-element blocks with System.arraycopy, which is faster than reading
      // each element by index. The loop then encodes each element in place.
      val encoded = new Array[AnyRef](size)
      values.copyToArray(encoded.asInstanceOf[Array[Any]])
      var i = 0
      while (i < size) {
        encoded(i) = elementEncoder(encoded(i).asInstanceOf[T])
        i += 1
      }
      new ArraySeq.ofRef(encoded).asJava
    }
  }

class MapEncoder[T](encoder: Encoder[T]) extends Encoder[Map[String, T]] :
  override def encode(schema: Schema): Map[String, T] => AnyRef = {
    val encodeT = encoder.encode(schema.getValueType)
    { value =>
      val map = new java.util.HashMap[String, Any]
      value match {
        // HashMap.foreachEntry walks the trie in the same order as foreach, so
        // the entries go into the Java map in the same order. It reads key and
        // value directly and skips the Tuple2 that foreach builds per entry.
        case hashMap: HashMap[String, T] @unchecked =>
          hashMap.foreachEntry((k, v) => map.put(k, encodeT.apply(v)))
        // Map1 to Map4 and other maps build tuples in foreachEntry as well.
        case _ => value.foreach { case (k, v) => map.put(k, encodeT.apply(v)) }
      }
      map
    }
  }

  // The direct writer calls the value encoder in HashMap order. Only reorder
  // built-in scalar encoders that cannot run user code. A composite value can
  // itself contain a custom encoder, so prepare the whole map generically there.
  override def directWriter(schema: Schema): DirectWriter[Map[String, T]] =
    DirectWriter.onlyFor(this, classOf[MapEncoder[?]], schema) {
      if ((encoder eq IntEncoder) || encoder.isInstanceOf[BoxEncoder[?]] ||
          (encoder eq BooleanBoxEncoder) || (encoder eq StringEncoder))
        new MapDirectWriter[T](this, schema, encoder.directWriter(schema.getValueType))
      else super.directWriter(schema)
    }
