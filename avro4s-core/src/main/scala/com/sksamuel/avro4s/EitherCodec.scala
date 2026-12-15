package com.sksamuel.avro4s

import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.Schema

object EitherCodec {
  /**
    * Bind two alternatives by their full Avro names, including `@AvroName` and
    * `@AvroNamespace`. Each side must have its own single, distinct branch.
    * The supplied schema still determines the wire order and the child schemas.
    *
    * {{{
    * given Codec[Either[Rejected, Accepted]] = EitherCodec.byName
    * }}}
    *
    * The default 5.x codecs prepare the sides in positional order. Use those
    * to read historical data written positionally against a reversed schema.
    * Enum symbol mapping is a separate choice, see [[EnumCodec]].
    */
  def byName[A: SchemaFor: Encoder: Decoder: TypeGuardedDecoding,
             B: SchemaFor: Encoder: Decoder: TypeGuardedDecoding]: Codec[Either[A, B]] = {
    val left = SchemaFor[A].schema
    val right = SchemaFor[B].schema
    if (left.isUnion || right.isUnion || left.getFullName == right.getFullName)
      throw new Avro4sConfigurationException("EitherCodec.byName requires two distinct, single-branch schemas")
    val encoder = Encoder.eitherEncoder[A, B]
    val decoder = Decoder.eitherDecoder[A, B]
    new Codec[Either[A, B]] {
      // Reorder only for child preparation. Direct I/O inherits the generic
      // fallback so Avro reads and writes indices in the original wire order.
      private def ordered(schema: Schema): Schema = {
        SchemaHelper.validateEitherSchema(schema)
        val first = schema.getTypes.get(0)
        val second = schema.getTypes.get(1)
        def matches(actual: Schema, expected: Schema): Boolean =
          actual.getType == expected.getType && actual.getFullName == expected.getFullName
        if (matches(first, left) && matches(second, right)) schema
        else if (matches(second, left) && matches(first, right)) Schema.createUnion(second, first)
        else throw new Avro4sConfigurationException(
          s"Either expected branches ${left.getFullName} and ${right.getFullName}, got ${first.getFullName} and ${second.getFullName}")
      }

      override def encode(schema: Schema): Either[A, B] => AnyRef = encoder.encode(ordered(schema))
      override def decode(schema: Schema): Any => Either[A, B] = decoder.decode(ordered(schema))
    }
  }
}
