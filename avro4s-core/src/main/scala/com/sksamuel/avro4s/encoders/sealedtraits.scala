package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.typeutils.EnumSymbols
import com.sksamuel.avro4s.{Avro4sEncodingException, Encoder}
import magnolia1.SealedTrait
import org.apache.avro.generic.GenericData
import org.apache.avro.Schema

object SealedTraits {
  def encoder[T](ctx: SealedTrait[Encoder, T]): Encoder[T] = new Encoder[T] {
    @transient private lazy val symbols = new EnumSymbols(ctx)

    override def encode(schema: Schema): T => AnyRef = {
      val symbolForSubtype: Map[SealedTrait.Subtype[Encoder, T, _], AnyRef] = symbols.in(schema).collect {
        case (st, symbol) if schema.hasEnumSymbol(symbol) => st -> GenericData.get.createEnum(symbol, schema)
      }.toMap
      { (value: T) => ctx.choose(value) { st =>
        symbolForSubtype.getOrElse(st.subtype, throw new Avro4sEncodingException(s"No symbol for $value in schema $schema"))
      } }
    }
  }
}