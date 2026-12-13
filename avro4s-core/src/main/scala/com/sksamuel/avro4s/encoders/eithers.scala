package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder}
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.Schema

trait EitherEncoders:
  private def element[T](encoder: Encoder[T], own: Schema, other: Schema, peer: Encoder[?]): Encoder[T] =
    peer match {
      case box: BoxEncoder[?] => UnionElement(encoder, SchemaHelper.narrowEitherSchema(own, other, box.isLong))
      case _ => UnionElement(encoder, own)
    }

  given eitherEncoder[A, B] (using a: Encoder[A], b: Encoder[B]): Encoder[Either[A, B]] with
    override def encode(schema: Schema): Either[A, B] => AnyRef = {
      require(schema.isUnion)

      val (leftSchema, rightSchema) = SchemaHelper.eitherSchemas(schema, a.isUnionEncoder, b.isUnionEncoder)

      val encodeA = element(a, leftSchema, rightSchema, b).encode(leftSchema)
      val encodeB = element(b, rightSchema, leftSchema, a).encode(rightSchema)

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
      val (leftSchema, rightSchema) = SchemaHelper.eitherSchemas(schema, a.isUnionEncoder, b.isUnionEncoder)
      val left = element(a, leftSchema, rightSchema, b).directWriter(leftSchema)
      val right = element(b, rightSchema, leftSchema, a).directWriter(rightSchema)
      new EitherDirectWriter(this, schema, left, right)
    }
