package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{DirectDecodingFailure, DirectReader, GenericValueReader}
import org.apache.avro.{Schema, SystemLimitException}
import org.apache.avro.generic.GenericDatumReader
import org.apache.avro.io.{BinaryDecoder, Decoder => AvroDecoder}

import java.io.EOFException
import java.nio.{ByteBuffer, ByteOrder}
import scala.collection.immutable.{ArraySeq, VectorBuilder}
import scala.collection.mutable
import scala.collection.mutable.{ArrayBuffer, ListBuffer}
import scala.reflect.ClassTag

/**
  * Direct reading of Avro arrays.
  *
  * Avro arrays arrive in blocks: a count, that many items, the next count, ... and 0.
  * The block checks and the allocation scope are the ones of Avro's fast reader, so
  * corrupt or hostile counts fail in the same way.
  *
  * When an element fails to convert, the remaining elements are still read and the
  * failure is thrown at the end. The input then stays at a datum boundary. The remaining
  * elements are read as generic values and not converted: the generic path stops
  * converting at the first failure too, so malformed data costs one exception per array.
  */
private[avro4s] object DirectArrays {

  /**
    * Same checks and messages as the fast reader's `checkArrayBlock`
    * (mirrors `FastReaderBuilder.checkArrayBlock` and
    * `GenericDatumReader.ensureAvailableCollectionBytes` in Avro 1.12.2).
    *
    * Avro's `ensureAvailableCollectionBytes` computes the element's minimum size on
    * every call, and that allocates an identity set. The minimum size depends only
    * on the schema, so it is computed once, at preparation (see [[minBytes]]).
    */
  def checkBlock(in: AvroDecoder, minBytes: Int, count: Long): Unit =
    if (count > 0) {
      if (minBytes == 0) SystemLimitException.checkMaxCollectionAllocation(count)
      else {
        val remaining = in.remainingBytes()
        if (remaining >= 0 && count * minBytes.toLong > remaining)
          throw new EOFException(s"Collection claims $count elements with at least $minBytes bytes each, but only $remaining bytes are available")
      }
    }

  /**
    * A copy of Avro's `GenericDatumReader.minBytesPerElement` (Avro 1.12.2), which is not public.
    *
    * Avro tracks the records on the current path in an identity set. This copy keeps them
    * in a list compared by identity: it allocates one cell per nested record instead of a
    * set per call, and nothing at all for element types without records. The result is the same.
    */
  def minBytes(schema: Schema): Int = minBytes(schema, Nil)

  private def minBytes(schema: Schema, path: List[Schema]): Int = schema.getType match {
    case Schema.Type.NULL => 0
    case Schema.Type.FIXED => schema.getFixedSize
    case Schema.Type.FLOAT => 4
    case Schema.Type.DOUBLE => 8
    case Schema.Type.RECORD =>
      // A schema already on the path is recursive: its minimum counts as 0, as in Avro.
      if (path.exists(_ eq schema)) 0
      else {
        val inner = schema :: path
        var sum = 0L
        val fields = schema.getFields.iterator
        while (fields.hasNext && sum < Int.MaxValue) sum += minBytes(fields.next().schema(), inner)
        math.min(sum, Int.MaxValue.toLong).toInt
      }
    // A union's branch index, and every other type, takes at least one byte.
    case _ => 1
  }

  /**
    * Reads all elements of one array and passes each to `add`.
    * `start` receives the first block count, so callers can size their buffer.
    * `unconverted` reads the elements after a failure. It is used only then.
    * The block loop and the allocation scope mirror the array reader of
    * `FastReaderBuilder.createArrayReader` (Avro 1.12.2).
    */
  inline def readElements[T](in: AvroDecoder,
                             element: DirectReader[T],
                             inline unconverted: GenericValueReader,
                             minBytes: Int,
                             inline start: Long => Unit,
                             inline add: T => Unit): Unit = {
    var failure: DirectDecodingFailure = null
    readBlocks(in, minBytes, start, count => {
      var i = 0L
      while (i < count) {
        if (failure == null) {
          try add(element.read(in))
          catch { case e: DirectDecodingFailure => failure = e }
        } else unconverted.read(in)
        i += 1
      }
    })
    if (failure != null) throw failure
  }

  inline def readBlocks(in: AvroDecoder, minBytes: Int, inline start: Long => Unit,
                        inline readBlock: Long => Unit): Unit = {
    // A scope per array, as in the fast reader, keeps the zero-byte element cap cumulative.
    SystemLimitException.beginCollectionAllocationScope()
    try {
      var count = in.readArrayStart()
      checkBlock(in, minBytes, count)
      start(count)
      while (count > 0) {
        readBlock(count)
        count = in.arrayNext()
        checkBlock(in, minBytes, count)
      }
    } finally SystemLimitException.endCollectionAllocationScope()
  }
}

// Only an ordinary BinaryDecoder can read consecutive values as raw bytes.
// Other decoders (including validating decoders) need one call per item.
private object FloatingPointArrays {
  inline def read[T: ClassTag](in: AvroDecoder, width: Int, inline scalar: => T,
                               inline copy: (ByteBuffer, Array[T], Int, Int) => Unit): Array[T] = {
    val binary = in.getClass eq classOf[BinaryDecoder]
    var chunk: Array[T] = null
    var bytes: ByteBuffer = null
    var builder: mutable.ArrayBuilder[T] = null
    DirectArrays.readBlocks(in, width, _ => (), count => {
      // checkBlock has verified the first block fits when Avro knows the remaining
      // length. Fill its result in place, keeping the temporary byte buffer bounded.
      val whole = chunk == null && binary && in.remainingBytes() >= 0
      if (whole) chunk = new Array[T](count.toInt)
      var left = count
      while (left > 0) {
        val n = GenericDatumReader.initialCollectionCapacity(left)
        // A second block (or a second chunk on an unknown-length stream)
        // needs a builder. Save the first values before reusing their array.
        if (!whole && chunk != null && builder == null) {
          builder = mutable.ArrayBuilder.make[T]
          builder.addAll(chunk)
        }
        if (chunk == null || chunk.length < n) chunk = new Array[T](n)
        val offset = if (whole) (count - left).toInt else 0
        if (n >= 16 && binary) {
          val length = n * width
          if (bytes == null || bytes.capacity() < length)
            bytes = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
          in.readFixed(bytes.array(), 0, length)
          copy(bytes, chunk, offset, n)
        } else {
          var i = 0
          while (i < n) {
            chunk(offset + i) = scalar
            i += 1
          }
        }
        if (builder != null) builder.addAll(chunk, 0, n)
        left -= n
      }
    })
    if (builder != null) builder.result()
    else if (chunk != null) chunk
    else new Array[T](0)
  }
}

private[decoders] object FloatArrayReader extends DirectReader[Array[Float]] {
  override def read(in: AvroDecoder): Array[Float] =
    FloatingPointArrays.read[Float](in, 4, in.readFloat(), (bytes, result, at, n) => bytes.asFloatBuffer().get(result, at, n))
}

private[decoders] object DoubleArrayReader extends DirectReader[Array[Double]] {
  override def read(in: AvroDecoder): Array[Double] =
    FloatingPointArrays.read[Double](in, 8, in.readDouble(), (bytes, result, at, n) => bytes.asDoubleBuffer().get(result, at, n))
}

/**
  * Reads an array into the target collection of a sequence decoder (see `sequenceDecoder`
  * in [[CollectionDecoders]] and [[SeqTarget]]).
  *
  *  - ListTarget (List, Seq): the List is built directly. The generic path builds Java
  *    lists the same way (`SeqDecoding.javaListToList`) and does not call `build` either.
  *  - VectorTarget: one exact array for up to 32 elements, which becomes the Vector's
  *    only storage, as in `SeqDecoding.decodeVector`. Larger arrays go into a VectorBuilder.
  *  - Generic (Set, custom `iterableDecoder`): an ArrayBuffer passed to `build`. The
  *    generic path passes an ArrayBuffer to the same `build` function too.
  *
  * `build` is never called on anything else: user functions are not probed.
  * The read methods keep their state in local variables. `readElements` is inlined
  * together with its `start` and `add` functions, so no closure or holder is allocated.
  */
private[decoders] final class SeqDirectReader[T, C](element: DirectReader[T],
                                                    elementType: Schema,
                                                    target: SeqTarget,
                                                    build: Iterable[T] => C) extends DirectReader[C] {
  private val minBytes = DirectArrays.minBytes(elementType)
  // Built at the first failure only, and kept: building a reader costs far more than using it.
  @transient private lazy val unconverted = new GenericValueReader(elementType)

  override def read(in: AvroDecoder): C = target match {
    case SeqTarget.ListTarget => readList(in).asInstanceOf[C]
    case SeqTarget.VectorTarget => readVector(in).asInstanceOf[C]
    case SeqTarget.Generic =>
      var buffer: ArrayBuffer[T] = null
      DirectArrays.readElements[T](in, element, unconverted, minBytes,
        count => buffer = new ArrayBuffer[T](GenericDatumReader.initialCollectionCapacity(count)),
        value => buffer += value)
      DirectReader.guard(build(buffer))
  }

  /**
    * Lists of up to four elements are built from local variables: exactly their cells,
    * without a ListBuffer. Longer lists use a ListBuffer: its `toList` returns the cells
    * it built, without a copy. Both give the same `::` cells as the generic path.
    */
  private def readList(in: AvroDecoder): List[T] = {
    var size = 0
    var e0, e1, e2, e3: T = null.asInstanceOf[T]
    var buffer: ListBuffer[T] = null
    DirectArrays.readElements[T](in, element, unconverted, minBytes, _ => (), value => {
      size match {
        case 0 => e0 = value
        case 1 => e1 = value
        case 2 => e2 = value
        case 3 => e3 = value
        case 4 => buffer = new ListBuffer[T].addOne(e0).addOne(e1).addOne(e2).addOne(e3).addOne(value)
        case _ => buffer.addOne(value)
      }
      size += 1
    })
    size match {
      case 0 => Nil
      case 1 => e0 :: Nil
      case 2 => e0 :: e1 :: Nil
      case 3 => e0 :: e1 :: e2 :: Nil
      case 4 => e0 :: e1 :: e2 :: e3 :: Nil
      case _ => buffer.toList
    }
  }

  /**
    * Up to 32 elements go into a plain array of the first block's size (the whole array in
    * the usual single-block case). `Vector.from` keeps such an array as the Vector's only
    * storage, so it is the result and no copy is made. Larger vectors go into a
    * VectorBuilder, which hands its 32-element blocks to the Vector without copying.
    */
  private def readVector(in: AvroDecoder): Vector[T] = {
    var small: Array[AnyRef] = null
    var size = 0
    var builder: VectorBuilder[T] = null
    DirectArrays.readElements[T](in, element, unconverted, minBytes,
      count =>
        if (count > SeqDirectReader.SmallVector) builder = new VectorBuilder[T]
        else if (count > 0) small = new Array[AnyRef](count.toInt),
      value =>
        if (builder != null) builder.addOne(value)
        else if (size < small.length) {
          small(size) = value.asInstanceOf[AnyRef]
          size += 1
        } else if (size < SeqDirectReader.SmallVector) {
          // A later block brought more elements: grow, at most to 32.
          small = java.util.Arrays.copyOf(small, math.min(SeqDirectReader.SmallVector, 2 * size))
          small(size) = value.asInstanceOf[AnyRef]
          size += 1
        } else {
          builder = new VectorBuilder[T]
          var i = 0
          while (i < size) {
            builder.addOne(small(i).asInstanceOf[T])
            i += 1
          }
          builder.addOne(value)
        })
    if (builder != null) builder.result()
    else if (size == 0) Vector.empty
    else {
      val values = if (size == small.length) small else java.util.Arrays.copyOf(small, size)
      // The cast only changes the static element type: the array holds T values.
      Vector.from(ArraySeq.unsafeWrapArray(values)).asInstanceOf[Vector[T]]
    }
  }
}

private object SeqDirectReader {
  /** Vectors up to this size are a single array (Vector1). */
  val SmallVector = 32
}

/** Reads an array into a Scala array of the element's ClassTag, like `toArray` on the generic path. */
private[decoders] final class ArrayDirectReader[T](element: DirectReader[T], elementType: Schema)
                                                  (using tag: ClassTag[T]) extends DirectReader[Array[T]] {
  private val minBytes = DirectArrays.minBytes(elementType)
  // Built at the first failure only, as in SeqDirectReader.
  @transient private lazy val unconverted = new GenericValueReader(elementType)

  override def read(in: AvroDecoder): Array[T] = {
    val builder = mutable.ArrayBuilder.make[T]
    // With an exact size hint the builder returns its own array without a final copy.
    DirectArrays.readElements[T](in, element, unconverted, minBytes,
      count => builder.sizeHint(GenericDatumReader.initialCollectionCapacity(count)),
      value => builder += value)
    builder.result()
  }
}
