package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder}
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.Schema

trait EitherEncoders:
  given eitherEncoder[A, B] (using a: Encoder[A], b: Encoder[B]): Encoder[Either[A, B]] with
    private def branches(schema: Schema): SchemaHelper.EitherBranches =
      SchemaHelper.bindEither(schema, a.isUnionEncoder, b.isUnionEncoder, a.unionEncoding, b.unionEncoding)

    override def encode(schema: Schema): Either[A, B] => AnyRef = {
      require(schema.isUnion)

      val bound = branches(schema)
      encodeOrdered(bound.left, bound.right)
    }

    private[avro4s] def encodeOrdered(leftSchema: Schema, rightSchema: Schema): Either[A, B] => AnyRef = {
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
      val bound = branches(schema)
      val left = UnionElement(a, bound.left).directWriter(bound.left)
      val right = UnionElement(b, bound.right).directWriter(bound.right)
      new EitherDirectWriter(this, schema, left, right)
    }
