package com.sksamuel.avro4s

import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.decoders.FieldSchemas
import org.apache.avro.Schema

object EitherCodec {
  /**
    * Bind two alternatives by their full Avro names, including `@AvroName` and
    * `@AvroNamespace`. Each side must have its own single, distinct branch.
    * The supplied schema still determines the wire order and the child schemas.
    * Both the physical type and full name must match, including any namespace
    * overrides. For example, time-millis (int) and time-micros (long) differ.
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
    val decoder = Decoder.prepareEither[A, B](ordered = true)
    new Codec[Either[A, B]] {
      // Reorder only for child preparation. Direct I/O inherits the generic
      // fallback so Avro reads and writes indices in the original wire order.
      private def pair(schema: Schema): (Schema, Schema) = {
        def matches(actual: Schema, expected: Schema): Boolean =
          actual.getType == expected.getType && actual.getFullName == expected.getFullName
        SchemaHelper.orderedPair(schema, s"Either[${left.getFullName}, ${right.getFullName}]")(
          matches(_, left), matches(_, right))
      }

      private def ordered(schema: Schema): Schema = {
        val (a, b) = pair(schema)
        if (a eq schema.getTypes.get(0)) schema else Schema.createUnion(a, b)
      }

      override def encode(schema: Schema): Either[A, B] => AnyRef = {
        val (a, b) = pair(schema)
        encoder.encodeOrdered(a, b)
      }
      override def decode(schema: Schema): Any => Either[A, B] = decoder.decode(ordered(schema))
      override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => Either[A, B] =
        decoder.decodeRaw(FieldSchemas.RawField(field.written, ordered(field.schema)))
    }
  }
}
