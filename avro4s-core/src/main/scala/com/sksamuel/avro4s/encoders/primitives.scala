package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder}
import org.apache.avro.Schema

import java.nio.ByteBuffer

// Each function returns the box it receives instead of unboxing and boxing again.
// See PrimitiveBoxes for why this saves one allocation per value and why it is safe.
trait PrimitiveEncoders {
  given LongEncoder: Encoder[Long] = new BoxEncoder[Long](PrimitiveBoxes.LongBox, Schema.Type.LONG)
  given Encoder[Int] = IntEncoder
  // GenericData has no union name for these boxes. Option and Either adapt
  // them to Avro ints without changing the box returned for scalar fields.
  given ShortEncoder: Encoder[Short] = new BoxEncoder[Short](PrimitiveBoxes.ShortBox, null)
  given ByteEncoder: Encoder[Byte] = new BoxEncoder[Byte](PrimitiveBoxes.ByteBox, null)
  given DoubleEncoder: Encoder[Double] = new BoxEncoder[Double](PrimitiveBoxes.DoubleBox, Schema.Type.DOUBLE)
  given FloatEncoder: Encoder[Float] = new BoxEncoder[Float](PrimitiveBoxes.FloatBox, Schema.Type.FLOAT)
  given BooleanEncoder: Encoder[Boolean] = BooleanBoxEncoder
}

object IntEncoder extends Encoder[Int] {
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
  private[encoders] def isLong: Boolean = branchType == Schema.Type.LONG

  override def encode(schema: Schema): T => AnyRef = box

  // Only Byte and Short lack a branch name. Keep the existing unboxing
  // checks, including for unexpected values received through type erasure.
  private[encoders] def forUnion(element: Schema): Encoder[T] =
    if (branchType == null && (element.getType == Schema.Type.INT ||
        (element.isUnion && element.getIndexNamed("int") != null)))
      new IntValueEncoder[T](value => box(value).asInstanceOf[java.lang.Number].intValue())
    else this

  override def directWriter(schema: Schema): DirectWriter[T] =
    NumberDirectWriter.forSchema(this, box, branchType, schema)
}

private[encoders] object UnionElement {
  def apply[T](encoder: Encoder[T], schema: Schema): Encoder[T] = encoder match {
    case boxed: BoxEncoder[T] => boxed.forUnion(schema)
    case _ => encoder
  }
}

private[avro4s] object BooleanBoxEncoder extends Encoder[Boolean] {
  override def encode(schema: Schema): Boolean => AnyRef = PrimitiveBoxes.BooleanBox

  override def directWriter(schema: Schema): DirectWriter[Boolean] = BooleanDirectWriter.forSchema(this, schema)
}
