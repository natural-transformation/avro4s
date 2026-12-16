package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder}
import org.apache.avro.Schema

import java.nio.ByteBuffer

// Each function returns the box it receives instead of unboxing and boxing again.
// See PrimitiveBoxes for why this saves one allocation per value and why it is safe.
trait PrimitiveEncoders {
  given LongEncoder: Encoder[Long] = new BoxEncoder[Long](PrimitiveBoxes.LongBox, Schema.Type.LONG)
  /** Reject overflow when a supplied legacy schema stores a Scala Long as an Avro int. */
  def checkedLong: Encoder[Long] = new Encoder.Delegating[Long](LongEncoder) {
    override def encode(schema: Schema): Long => AnyRef =
      if (schema.getType == Schema.Type.INT) value => Int.box(Math.toIntExact(value))
      else super.encode(schema)
  }
  given Encoder[Int] = IntEncoder
  // GenericData has no union name for these boxes. Option and Either adapt
  // them to Avro ints without changing the box returned for scalar fields.
  given ShortEncoder: Encoder[Short] = new BoxEncoder[Short](PrimitiveBoxes.ShortBox, null)
  given ByteEncoder: Encoder[Byte] = new BoxEncoder[Byte](PrimitiveBoxes.ByteBox, null)
  /** Opt in to Avro's boxed Integer representation for scalar int schemas as well as unions. */
  def shortAsInt: Encoder[Short] = asInt(ShortEncoder)
  def byteAsInt: Encoder[Byte] = asInt(ByteEncoder)

  // Keep the normal checks for custom schemas. In particular a Short with a
  // long schema must never write an Integer into a neighboring date branch.
  private def asInt[T](encoder: Encoder[T]): Encoder[T] = new Encoder[T] {
    override private[avro4s] def unionEncoding: Encoder.UnionType = Encoder.UnionType.Narrow
    override def encode(schema: Schema): T => AnyRef = UnionElement(encoder, schema).encode(schema)
    override def directWriter(schema: Schema): DirectWriter[T] = UnionElement(encoder, schema).directWriter(schema)
  }
  given DoubleEncoder: Encoder[Double] = new BoxEncoder[Double](PrimitiveBoxes.DoubleBox, Schema.Type.DOUBLE)
  given FloatEncoder: Encoder[Float] = new BoxEncoder[Float](PrimitiveBoxes.FloatBox, Schema.Type.FLOAT)
  given BooleanEncoder: Encoder[Boolean] = BooleanBoxEncoder
}

object IntEncoder extends Encoder[Int] {
  override private[avro4s] def unionEncoding: Encoder.UnionType = Encoder.UnionType.Int

  override def encode(schema: Schema): Int => AnyRef = PrimitiveBoxes.IntBox

  override def directWriter(schema: Schema): DirectWriter[Int] =
    NumberDirectWriter.forSchema(this, PrimitiveBoxes.IntBox, Schema.Type.INT, schema)
}

/**
  * The encoder of a boxed JVM number. Its encode function is one of the [[PrimitiveBoxes]],
  * exactly as before. It used to be an anonymous `Encoder(f)`; a named class can also
  * give its direct writer.
  *
  * @param branchType the type of the union branch GenericData picks for the box, or null for none.
  */
private[avro4s] final class BoxEncoder[T](box: Any => AnyRef, branchType: Schema.Type) extends Encoder[T] {
  override private[avro4s] def unionEncoding: Encoder.UnionType = branchType match {
    case null => Encoder.UnionType.Narrow
    case Schema.Type.LONG => Encoder.UnionType.Long
    case Schema.Type.FLOAT => Encoder.UnionType.Float
    case Schema.Type.DOUBLE => Encoder.UnionType.Double
    case _ => Encoder.UnionType.Other
  }

  override def encode(schema: Schema): T => AnyRef = box

  override def directWriter(schema: Schema): DirectWriter[T] =
    NumberDirectWriter.forSchema(this, box, branchType, schema)
}

private[encoders] object UnionElement {
  // Adapt the result, so contramap and transparent decorators still run.
  def apply[T](encoder: Encoder[T], schema: Schema): Encoder[T] =
    if (encoder.unionEncoding == Encoder.UnionType.Narrow && (schema.getType == Schema.Type.INT ||
        (schema.isUnion && schema.getIndexNamed("int") != null))) {
      val encode = encoder.encode(schema)
      new IntValueEncoder[T](value => encode(value).asInstanceOf[java.lang.Number].intValue())
    } else encoder
}

private[avro4s] object BooleanBoxEncoder extends Encoder[Boolean] {
  override private[avro4s] def unionEncoding = Encoder.UnionType.Bool
  override def encode(schema: Schema): Boolean => AnyRef = PrimitiveBoxes.BooleanBox

  override def directWriter(schema: Schema): DirectWriter[Boolean] = BooleanDirectWriter.forSchema(this, schema)
}
