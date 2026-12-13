package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder, TypeGuardedDecoding}
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.Schema

trait EitherDecoders:
  private def branchGuard(g: TypeGuardedDecoding[?], own: Schema, other: Schema,
                          peer: TypeGuardedDecoding[?]): PartialFunction[Any, Boolean] =
    if (g.isInstanceOf[TypeGuardedDecoding.NarrowGuard[?]])
      g.guard(SchemaHelper.narrowEitherSchema(own, other, peer.isInstanceOf[TypeGuardedDecoding.LongGuard]))
    else g.guard(own)

  given eitherDecoder[A, B](using leftDecoder: Decoder[A],
                            leftGuard: TypeGuardedDecoding[A],
                            rightDecoder: Decoder[B],
                            rightGuard: TypeGuardedDecoding[B]): Decoder[Either[A, B]] = new Decoder[Either[A, B]] {

    override def decode(schema: Schema): Any => Either[A, B] = {
      require(schema.isUnion)

      val (leftSchema, rightSchema) = SchemaHelper.eitherSchemas(schema, leftDecoder.isUnionDecoder, rightDecoder.isUnionDecoder)

      val leftDecode = leftDecoder.decode(leftSchema)
      val rightDecode = rightDecoder.decode(rightSchema)

      val leftP = branchGuard(leftGuard, leftSchema, rightSchema, rightGuard)
      val rightP = branchGuard(rightGuard, rightSchema, leftSchema, leftGuard)

      { value =>
        if (leftP.isDefinedAt(value)) {
          if (leftGuard.yieldsTo(value, leftSchema, rightSchema) && rightP.isDefinedAt(value)) Right(rightDecode(value))
          else Left(leftDecode(value))
        } else if (rightP.isDefinedAt(value)) {
          Right(rightDecode(value))
        } else {
          val nameA = leftSchema.getFullName
          val nameB = rightSchema.getFullName
          throw new Avro4sDecodingException(s"Could not decode $value into Either[$nameA, $nameB]", value)
        }
      }
    }
  }
