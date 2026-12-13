package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder}
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.Schema

trait EitherEncoders:
  given eitherEncoder[A, B] (using a: Encoder[A], b: Encoder[B]): Encoder[Either[A, B]] with
    override def encode(schema: Schema): Either[A, B] => AnyRef = {
      require(schema.isUnion)

      val (leftSchema, rightSchema) = SchemaHelper.eitherSchemas(schema, a.isUnionEncoder, b.isUnionEncoder)

      val encodeA = UnionElement(a, schema).encode(leftSchema)
      val encodeB = UnionElement(b, schema).encode(rightSchema)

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
      val left = UnionElement(a, schema).directWriter(leftSchema)
      val right = UnionElement(b, schema).directWriter(rightSchema)
      new EitherDirectWriter(this, schema, left, right)
    }
