package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder}
import org.apache.avro.Schema
import com.sksamuel.avro4s.typeutils.EnumSymbols
import org.apache.avro.generic.GenericData
import magnolia1.SealedTrait

object SealedTraits {

  def decoder[T](ctx: magnolia1.SealedTrait[Decoder, T]): Decoder[T] = new Decoder[T] {
    // Transient, because a decode function holds on to this decoder.
    @transient private lazy val symbols = new EnumSymbols(ctx)

    override def decode(schema: Schema): Any => T = {
      require(schema.getType == Schema.Type.ENUM)
      val typeForSymbol: Map[String, SealedTrait.Subtype[Decoder, T, _]] =
        symbols.in(schema).map((st, symbol) => symbol -> st).toMap

      { case value: GenericData.EnumSymbol =>
        val symtype = typeForSymbol.getOrElse(value.toString,
          throw new Avro4sDecodingException(s"Unknown symbol $value for ${ctx.typeInfo.full}. Expected one of ${typeForSymbol.keys.toSeq.sorted.mkString(", ")}", value))
        val tc = symtype.typeclass
        tc.decode(value.getSchema)(value)
      }
    }
  }
}
