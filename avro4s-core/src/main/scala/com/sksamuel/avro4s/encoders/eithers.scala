package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder}
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.Schema

trait EitherEncoders:
  given eitherEncoder[A, B] (using a: Encoder[A], b: Encoder[B]): Encoder[Either[A, B]] with
    private def branches(schema: Schema): (Schema, Schema) = {
      val (left, right) = SchemaHelper.eitherSchemas(schema, a.isUnionEncoder, b.isUnionEncoder)
      // Built-in plain numbers use the branch of their Avro box in either order.
      // Prepare both against that branch as well, including checked Long writes.
      if (a.unionNumber.usesInt && b.unionNumber == Encoder.UnionNumber.Long && SchemaHelper.reversedIntLong(left, right) ||
          b.unionNumber.usesInt && a.unionNumber == Encoder.UnionNumber.Long && SchemaHelper.reversedIntLong(right, left))
        (right, left)
      else (left, right)
    }

    override def encode(schema: Schema): Either[A, B] => AnyRef = {
      require(schema.isUnion)

      val (leftSchema, rightSchema) = branches(schema)

      val encodeA = UnionElement(a, leftSchema).encode(leftSchema)
      val encodeB = UnionElement(b, rightSchema).encode(rightSchema)

      { value =>
        value match {
          case Left(l) => encodeA(l)
          case Right(r) => encodeB(r)
        }
      }
    }

    // The same checks and preparation order as encode.
    override def directWriter(schema: Schema): DirectWriter[Either[A, B]] = {
      require(schema.isUnion)
      val (leftSchema, rightSchema) = branches(schema)
      val left = UnionElement(a, leftSchema).directWriter(leftSchema)
      val right = UnionElement(b, rightSchema).directWriter(rightSchema)
      new EitherDirectWriter(this, schema, left, right)
    }
