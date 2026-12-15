package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder, DirectReader, GenericValueReader, TypeGuardedDecoding}
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.generic.GenericData
import org.apache.avro.io.{Decoder as AvroDecoder}

trait EitherDecoders:
  private def branchGuard(g: TypeGuardedDecoding[?], own: Schema, other: Schema,
                          peer: TypeGuardedDecoding[?]): PartialFunction[Any, Boolean] =
    if (g.isInstanceOf[TypeGuardedDecoding.NarrowGuard[?]] && peer.isInstanceOf[TypeGuardedDecoding.LongGuard] &&
        SchemaHelper.reversedIntLong(own, other)) g.guard(other)
    else g.guard(own)

  given eitherDecoder[A, B](using leftDecoder: Decoder[A],
                            leftGuard: TypeGuardedDecoding[A],
                            rightDecoder: Decoder[B],
                            rightGuard: TypeGuardedDecoding[B]): Decoder[Either[A, B]] = new Decoder[Either[A, B]] {

    // A custom guard, a reversed numeric pair or a flattened union can have
    // different dispatch rules. Logical conversions can change the datum too.
    private def useAvro(left: Schema, right: Schema): Boolean =
      leftGuard.acceptsAvroBranch(left, rightGuard) && rightGuard.acceptsAvroBranch(right, leftGuard) &&
        !DirectReader.hasConversion(left) && !DirectReader.hasConversion(right)

    override def directReader(schema: Schema): DirectReader[Either[A, B]] =
      if (schema.isUnion && schema.getTypes.size == 2 && useAvro(schema.getTypes.get(0), schema.getTypes.get(1))) {
        val left = leftDecoder.directReader(schema.getTypes.get(0))
        val right = rightDecoder.directReader(schema.getTypes.get(1))
        new DirectReader[Either[A, B]] {
          override def read(in: AvroDecoder): Either[A, B] =
            if (GenericValueReader.unionIndex(in, 2) == 0) Left(left.read(in)) else Right(right.read(in))
        }
      } else super.directReader(schema)

    override def decode(schema: Schema): Any => Either[A, B] = {
      require(schema.isUnion)

      val (leftSchema, rightSchema) = SchemaHelper.eitherSchemas(schema, leftDecoder.isUnionDecoder, rightDecoder.isUnionDecoder)

      val leftDecode = leftDecoder.decode(leftSchema)
      val rightDecode = rightDecoder.decode(rightSchema)

      val leftP = branchGuard(leftGuard, leftSchema, rightSchema, rightGuard)
      val rightP = branchGuard(rightGuard, rightSchema, leftSchema, leftGuard)
      val resolve = useAvro(leftSchema, rightSchema)

      { value =>
        // Hand-built records can contain Scala values, raw byte arrays or
        // legacy Java enums unknown to GenericData. Keep the guards for them.
        val index =
          if (!resolve) -1
          else try GenericData.get().resolveUnion(schema, value)
          catch { case _: AvroRuntimeException => -1 }
        if (index == 0) Left(leftDecode(value))
        else if (index == 1) Right(rightDecode(value))
        else if (leftP.isDefinedAt(value)) {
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
