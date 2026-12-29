package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder}
import com.sksamuel.avro4s.DirectReader
import org.apache.avro.Schema
import scala.collection.immutable.HashMap
import scala.collection.mutable
import scala.jdk.CollectionConverters._

import scala.reflect.ClassTag
import scala.jdk.CollectionConverters._

class ArrayDecoder[T: ClassTag](decoder: Decoder[T]) extends Decoder[Array[T]] :
  def decode(schema: Schema): Any => Array[T] = {
    require(schema.getType == Schema.Type.ARRAY, {
      s"Require schema type ARRAY (was $schema)"
    })
    elements(decoder.decode(schema.getElementType))
  }

  override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => Array[T] =
    if ((getClass eq classOf[ArrayDecoder[?]]) && field.schema.getType == Schema.Type.ARRAY)
      elements(decoder.decodeRaw(field.child))
    else decode(field.schema)

  private def elements(decodeT: Any => T): Any => Array[T] =
    { value =>
      value match {
        case array: Array[_] => array.map(decodeT)
        // Java and Scala lists decode straight into the result array.
        case list: java.util.List[_] if SeqDecoding.sizeIsExact(list) => SeqDecoding.javaListToArray(list, decodeT)
        case list: java.util.Collection[_] => list.asScala.map(decodeT).toArray
        case list: List[_] => SeqDecoding.listToArray(list, decodeT)
        case list: Iterable[_] => list.map(decodeT).toArray
        case other => throw new Avro4sDecodingException("Unsupported array " + other, value)
      }
    }
  // Reads the elements straight into the result array. Other schemas fall back.
  // A user's subclass falls back too, because it may override decode.
  override def directReader(schema: Schema): DirectReader[Array[T]] =
    if ((getClass eq classOf[ArrayDecoder[?]]) && DirectReader.isPlain(schema, Schema.Type.ARRAY)) {
      val element = schema.getElementType
      val tag = summon[ClassTag[T]]
      // Each built-in has a distinct class that survives Java serialization.
      if ((decoder.getClass eq Decoder[Float].getClass) && (tag eq ClassTag.Float) && DirectReader.isPlain(element, Schema.Type.FLOAT))
        FloatArrayReader.asInstanceOf[DirectReader[Array[T]]]
      else if ((decoder.getClass eq Decoder[Double].getClass) && (tag eq ClassTag.Double) && DirectReader.isPlain(element, Schema.Type.DOUBLE))
        DoubleArrayReader.asInstanceOf[DirectReader[Array[T]]]
      else new ArrayDirectReader[T](decoder.directReader(element), element)
    } else super.directReader(schema)

trait CollectionDecoders:
  given[T: ClassTag](using decoder: Decoder[T]): Decoder[Array[T]] = ArrayDecoder[T](decoder)
  given[T](using decoder: Decoder[T]): Decoder[List[T]] =
    sequenceDecoder(decoder, _.toList, SeqTarget.ListTarget)
  // Decoding a Java list to a Seq has always given a List.
  given[T](using decoder: Decoder[T]): Decoder[Seq[T]] =
    sequenceDecoder(decoder, _.toSeq, SeqTarget.ListTarget)
  given[T](using decoder: Decoder[T]): Decoder[Set[T]] = iterableDecoder(decoder, _.toSet)
  given[T](using decoder: Decoder[T]): Decoder[Vector[T]] =
    sequenceDecoder(decoder, _.toVector, SeqTarget.VectorTarget)
  given[T](using decoder: Decoder[T]): Decoder[Map[String, T]] = new MapDecoder[T](decoder)

  def iterableDecoder[T, C[X] <: Iterable[X]](decoder: Decoder[T],
                                              build: Iterable[T] => C[T]): Decoder[C[T]] =
    sequenceDecoder(decoder, build, SeqTarget.Generic)

  /**
    * The decoder behind every Scala collection given.
    *
    * `target` says which direct path to try (see SeqDecoding.direct). It
    * returns null for every input it does not know. Those inputs take the
    * original generic path: map the input, then `build` the target from the
    * mapped collection. `target` must match `build`: ListTarget gives a List
    * and VectorTarget gives a Vector.
    */
  private def sequenceDecoder[T, C[X] <: Iterable[X]](decoder: Decoder[T],
                                                      build: Iterable[T] => C[T],
                                                      target: SeqTarget): Decoder[C[T]] =
    new Decoder[C[T]] {
      def decode(schema: Schema): Any => C[T] = {
        require(schema.getType == Schema.Type.ARRAY, {
          s"Require schema type ARRAY (was $schema)"
        })
        elements(decoder.decode(schema.getElementType))
      }

      override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => C[T] =
        if (field.schema.getType == Schema.Type.ARRAY) elements(decoder.decodeRaw(field.child))
        else decode(field.schema)

      private def elements(decodeT: Any => T): Any => C[T] =
        { value =>
          val decoded = SeqDecoding.direct(target, value, decodeT).asInstanceOf[C[T]]
          if (decoded != null) decoded
          else value match {
            case list: java.util.Collection[_] => build(list.asScala.map(decodeT))
            case list: Iterable[_] => build(list.map(decodeT))
            case array: Array[_] =>
              // converting array to Seq in order to avoid requiring ClassTag[T] as does arrayDecoder.
              build(array.toSeq.map(decodeT))
            case other => throw new Avro4sDecodingException("Unsupported collection type " + other, value)
          }
        }
      // Reads the elements straight into the target collection. See SeqDirectReader.
      // Other schemas fall back, so they fail in decode's `require` as before.
      override def directReader(schema: Schema): DirectReader[C[T]] =
        if (DirectReader.isPlain(schema, Schema.Type.ARRAY))
          new SeqDirectReader[T, C[T]](decoder.directReader(schema.getElementType), schema.getElementType, target, build)
        else super.directReader(schema)
    }

class MapDecoder[T](decoder: Decoder[T]) extends Decoder[Map[String, T]] :
  override def decode(schema: Schema): Any => Map[String, T] = {
    require(schema.getType == Schema.Type.MAP)
    values(decoder.decode(schema.getValueType))
  }

  override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => Map[String, T] =
    if ((getClass eq classOf[MapDecoder[?]]) && field.schema.getType == Schema.Type.MAP)
      values(decoder.decodeRaw(field.child))
    else decode(field.schema)

  private def values(decode: Any => T): Any => Map[String, T] =
    { value =>
      value match {
        case map: java.util.Map[_, _] =>
          // Map.newBuilder makes a map of each of the first four entries, and a HashMap when there are
          // more. To make the HashMap at once is faster.
          val large = map.size > 4
          val builder: mutable.Builder[(String, T), Map[String, T]] =
            if (large) HashMap.newBuilder[String, T] else Map.newBuilder[String, T]
          val entries = map.entrySet().iterator()
          while (entries.hasNext) {
            val entry = entries.next()
            builder += entry.getKey.toString -> decode(entry.getValue)
          }
          val decoded = builder.result()
          if (large && decoded.size <= 4) inEntryOrder(map, decoded) else decoded
      }
    }
  // Keys can have the same text. If few are left, Map.newBuilder would have kept them in their order.
  // Another thread may have changed the map since, so `decoded` says which values there are.
  private def inEntryOrder(map: java.util.Map[_, _], decoded: Map[String, T]): Map[String, T] = {
    val builder = Map.newBuilder[String, T]
    map.keySet().forEach { key =>
      val text = String.valueOf(key)
      decoded.get(text).foreach(value => builder += text -> value)
    }
    (builder ++= decoded).result()
  }

  // MapDirectReader converts values as they arrive. Only known scalar decoders
  // can run before Avro drops overwritten entries and orders the surviving keys.
  // Check identity before preparation: even a mapped or nested decoder can run
  // user code, and falling back after preparing it would prepare it twice.
  private def canDecodeInWireOrder(value: Schema): Boolean =
    !DirectReader.hasConversion(value) && (value.getType match {
      case Schema.Type.STRING =>
        (decoder eq StringDecoder) || (decoder eq ZeroPaddedStringDecoder) ||
          (decoder eq UTF8Decoder) || (decoder eq CharSequenceDecoder) || (decoder eq UUIDDecoder)
      case Schema.Type.INT =>
        (decoder eq Decoder.IntDecoder) || (decoder eq Decoder[Long]) || (decoder eq Decoder[Short]) || (decoder eq Decoder[Byte])
      case Schema.Type.LONG => decoder eq Decoder[Long]
      case Schema.Type.DOUBLE => decoder eq Decoder[Double]
      case Schema.Type.FLOAT => decoder eq Decoder[Float]
      case Schema.Type.BOOLEAN => decoder eq Decoder[Boolean]
      case Schema.Type.BYTES | Schema.Type.FIXED => (decoder eq ArrayByteDecoder) || (decoder eq ByteBufferDecoder)
      case _ => false
    })

  override def directReader(schema: Schema): DirectReader[Map[String, T]] =
    if ((getClass eq classOf[MapDecoder[?]]) && DirectReader.isPlain(schema, Schema.Type.MAP) &&
        canDecodeInWireOrder(schema.getValueType))
      new MapDirectReader[T](decoder.directReader(schema.getValueType), decoder, schema)
    else super.directReader(schema)
