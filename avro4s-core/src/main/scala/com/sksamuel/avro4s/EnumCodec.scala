package com.sksamuel.avro4s

import com.sksamuel.avro4s.typeutils.{DatatypeShape, SealedTraitShape}
import magnolia1.{CaseClass, Derivation, SealedTrait}
import org.apache.avro.Schema

import scala.deriving.Mirror

/**
  * A codec with the [[EnumMapping]] that you choose, for a sealed trait of case objects, or for a Scala 3
  * enum whose cases have no parameters. The derived codecs of avro4s 5.x are
  * [[EnumMapping.LegacyPositional]].
  *
  * {{{
  * enum Size { case Small, Large }
  *
  * object Size {
  *   given Codec[Size] = EnumCodec(EnumMapping.ByName)
  * }
  * }}}
  *
  * In the companion object, the codec is used for every `Size` that is read or written, also inside other
  * types. Anywhere else, it has to be imported with `.given` in each file that derives a codec of a type
  * with a `Size` in it. Where it is not, the derived codec is used instead, without an error.
  *
  * The enum itself must not say `derives Encoder` or `derives Decoder` too: from Scala 3.7, those go
  * before the codec. If a sealed trait extends another one, each of them needs its own codec.
  */
final class EnumCodec[T](encoder: Encoder[T], decoder: Decoder[T]) extends Codec[T] {
  override def encode(schema: Schema): T => AnyRef = encoder.encode(schema)
  override def decode(schema: Schema): Any => T = decoder.decode(schema)
}

object EnumCodec {

  inline def apply[T](mapping: EnumMapping)(using mirror: Mirror.SumOf[T]): EnumCodec[T] = {
    // Two methods, because the code for a large enum does not fit in one.
    def encoder = EncoderDerivation(mapping).derivedMirrorSum[T](mirror)
    def decoder = DecoderDerivation(mapping).derivedMirrorSum[T](mirror)
    new EnumCodec[T](encoder, decoder)
  }

  /** Derives only the encoder of the enum itself. Those of its cases are the usual ones. */
  final class EncoderDerivation(mapping: EnumMapping) extends Derivation[Encoder] {
    override def join[T](ctx: CaseClass[Encoder, T]): Encoder[T] = Encoder.join(ctx)

    override def split[T](ctx: SealedTrait[Encoder, T]): Encoder[T] = {
      requireEnum(ctx)
      encoders.SealedTraits.encoder(ctx, mapping)
    }
  }

  /** Derives only the decoder of the enum itself. Those of its cases are the usual ones. */
  final class DecoderDerivation(mapping: EnumMapping) extends Derivation[Decoder] {
    override def join[T](ctx: CaseClass[Decoder, T]): Decoder[T] = Decoder.join(ctx)

    override def split[T](ctx: SealedTrait[Decoder, T]): Decoder[T] = {
      requireEnum(ctx)
      decoders.SealedTraits.decoder(ctx, mapping)
    }
  }

  private def requireEnum(ctx: SealedTrait[?, ?]): Unit =
    if (DatatypeShape.of(ctx) != SealedTraitShape.Enum)
      throw new Avro4sConfigurationException(s"${ctx.typeInfo.full} is not an enum: some of its subtypes are not objects")
}
