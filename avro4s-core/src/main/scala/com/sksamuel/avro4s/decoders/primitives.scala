package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder, Encoder}
import com.sksamuel.avro4s.{DirectReader, StrictDecoding}
import org.apache.avro.Schema

trait PrimitiveDecoders {

  private def numberType(schema: Schema): Schema.Type =
    if (schema.isUnion) FieldSchemas.withoutNulls(schema).getType else schema.getType

  given Decoder[Byte] = new StrictNullCheckingDecoder[Byte]("BYTE") {
    override private[avro4s] def unionDecoding = Encoder.UnionType.Narrow
    override def decode(value: Any): Byte = value match {
      case b: Byte => b
      case _ => value.asInstanceOf[Int].byteValue
    }

    // An INT datum is an Integer on the generic path. Read it without the box.
    override def directReader(schema: Schema): DirectReader[Byte] =
      if (DirectReader.isPlain(schema, Schema.Type.INT)) PrimitiveReaders.byteReader
      else super.directReader(schema)
  }

  given Decoder[Short] = new BasicDecoder[Short] {
    override private[avro4s] def unionDecoding = Encoder.UnionType.Narrow
    override def decode(value: Any): Short = value match {
      case b: Byte => b
      case s: Short => s
      case i: Int => i.toShort
    }

    override def directReader(schema: Schema): DirectReader[Short] =
      if (DirectReader.isPlain(schema, Schema.Type.INT)) PrimitiveReaders.shortReader
      else super.directReader(schema)
  }

  given IntDecoder: Decoder[Int] = new BoxReusingDecoder[Int](classOf[java.lang.Integer]) {
    override private[avro4s] def unionDecoding = Encoder.UnionType.Int
    override def decode(value: Any): Int = value match {
      case byte: Byte => byte.toInt
      case short: Short => short.toInt
      case int: Int => int
      case other => throw new Avro4sDecodingException(s"Cannot convert $other to type INT", value)
    }

    // Other schema types fall back, so they keep the generic error messages.
    override def directReader(schema: Schema): DirectReader[Int] =
      if (DirectReader.isPlain(schema, Schema.Type.INT)) PrimitiveReaders.intReader
      else super.directReader(schema)
  }

  given Decoder[Long] = new BoxReusingDecoder[Long](classOf[java.lang.Long]) {
    override private[avro4s] def unionDecoding = Encoder.UnionType.Long
    override def decode(value: Any): Long = value match {
      case byte: Byte => byte.toLong
      case short: Short => short.toLong
      case int: Int => int.toLong
      case long: Long => long
      case other => throw new Avro4sDecodingException(s"Cannot convert $other to type LONG", value)
    }

    override def directReader(schema: Schema): DirectReader[Long] =
      if (DirectReader.isPlain(schema, Schema.Type.LONG)) PrimitiveReaders.longReader
      else if (DirectReader.isPlain(schema, Schema.Type.INT)) PrimitiveReaders.longFromIntReader
      else super.directReader(schema)
  }

  given Decoder[Double] = new BoxReusingDecoder[Double](classOf[java.lang.Double]) {
    override private[avro4s] def unionDecoding = Encoder.UnionType.Double
    // With no resolving reader Avro returns the writer's numeric box. Only
    // widen a value of the declared type, keeping malformed data detectable.
    override def decode(schema: Schema): Any => Double = numberType(schema) match {
      case Schema.Type.INT => { case n: Int => n.toDouble; case value => decode(value) }
      case Schema.Type.LONG => { case n: Long => n.toDouble; case value => decode(value) }
      case Schema.Type.FLOAT => { case n: Float => n.toDouble; case value => decode(value) }
      case _ => super.decode(schema)
    }

    override def decode(value: Any): Double = value match {
      case d: Double => d
      case d: java.lang.Double => d
    }

    override def directReader(schema: Schema): DirectReader[Double] =
      if (DirectReader.isPlain(schema, Schema.Type.DOUBLE)) PrimitiveReaders.doubleReader
      else super.directReader(schema)
  }

  given Decoder[Float] = new BoxReusingDecoder[Float](classOf[java.lang.Float]) {
    override private[avro4s] def unionDecoding = Encoder.UnionType.Float
    override def decode(schema: Schema): Any => Float = numberType(schema) match {
      case Schema.Type.INT => { case n: Int => n.toFloat; case value => decode(value) }
      case Schema.Type.LONG => { case n: Long => n.toFloat; case value => decode(value) }
      case _ => super.decode(schema)
    }

    override def decode(value: Any): Float = value match {
      case f: Float => f
      case f: java.lang.Float => f
    }

    override def directReader(schema: Schema): DirectReader[Float] =
      if (DirectReader.isPlain(schema, Schema.Type.FLOAT)) PrimitiveReaders.floatReader
      else super.directReader(schema)
  }

  given Decoder[Boolean] = new StrictNullCheckingDecoder[Boolean]("BOOLEAN") {
    override private[avro4s] def unionDecoding = Encoder.UnionType.Bool
    override def decode(value: Any): Boolean = value.asInstanceOf[Boolean]

    override def directReader(schema: Schema): DirectReader[Boolean] =
      if (DirectReader.isPlain(schema, Schema.Type.BOOLEAN)) PrimitiveReaders.booleanReader
      else super.directReader(schema)
  }
}

/**
  * The direct readers of the primitive decoders. They hold no state, so one instance
  * of each is shared, and preparing them allocates nothing.
  */
private object PrimitiveReaders {
  val byteReader: DirectReader[Byte] = DirectReader.of(_.readInt().byteValue)
  val shortReader: DirectReader[Short] = DirectReader.of(_.readInt().toShort)
  val intReader: DirectReader[Int] = DirectReader.of(_.readInt())
  val longReader: DirectReader[Long] = DirectReader.of(_.readLong())
  // An INT datum is an Integer on the generic path, which the Long decoder widens.
  val longFromIntReader: DirectReader[Long] = DirectReader.of(_.readInt().toLong)
  val doubleReader: DirectReader[Double] = DirectReader.of(_.readDouble())
  val floatReader: DirectReader[Float] = DirectReader.of(_.readFloat())
  val booleanReader: DirectReader[Boolean] = DirectReader.of(_.readBoolean())
}

/**
  * A [[BasicDecoder]] is one that does not require the [[Schema]].
  */
trait BasicDecoder[T] extends Decoder[T] :
  def decode(value: Any): T
  override def decode(schema: Schema): Any => T = { value => decode(value) }


/** Preserves 5.x null coercion unless this prepared decoder or its calling scope is strict. */
private[avro4s] abstract class StrictNullCheckingDecoder[T](name: String) extends BasicDecoder[T] {
  override def decode(schema: Schema): Any => T = {
    // Retained for nested decoding through lazy Scala collections.
    val strict = StrictDecoding.enabled
    value => {
      if (value == null && (strict || StrictDecoding.enabled))
        throw new Avro4sDecodingException(s"Cannot convert null to type $name", value)
      decode(value)
    }
  }
}

/**
  * A [[BasicDecoder]] for a primitive whose Avro input usually arrives already boxed
  * in the right class, for example a `java.lang.Integer` for an `Int` field.
  *
  * The prepared function is erased to `Object => Object`, so a plain `value => decode(value)`
  * unboxes the input and boxes the result again: a new Integer, Long, Float or Double per call.
  * This function returns the input box itself when its class is exactly `boxClass`.
  * Boxes are immutable, so sharing them is safe, and callers unbox them as before.
  * Every other input still goes through `decode(value)`, which keeps the conversions
  * (Byte or Short to Int, Int to Long, ...) and the exceptions for unsupported inputs.
  */
private[avro4s] abstract class BoxReusingDecoder[T](boxClass: Class[?]) extends BasicDecoder[T] :
  override def decode(schema: Schema): Any => T = {
    val reuseBox: Any => Any = value =>
      if (value != null && (value.getClass eq boxClass)) value else decode(value)
    // Safe because Function1[Any, T] and Function1[Any, Any] erase to the same class.
    // Function1 has no specialised variant for an `Any` argument, so every caller
    // goes through `apply(Object): Object` and unboxes the result itself.
    reuseBox.asInstanceOf[Any => T]
  }
