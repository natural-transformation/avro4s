package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder, EnumMapping}
import org.apache.avro.Schema
import com.sksamuel.avro4s.typeutils.{EnumOrdering, EnumSymbols}
import org.apache.avro.generic.GenericData
import magnolia1.SealedTrait

object SealedTraits {

  // The mapping of the derived decoders. In the next major version it becomes ByName.
  def decoder[T](ctx: magnolia1.SealedTrait[Decoder, T]): Decoder[T] = decoder(ctx, EnumMapping.LegacyPositional)

  private[avro4s] def decoder[T](ctx: magnolia1.SealedTrait[Decoder, T], mapping: EnumMapping): Decoder[T] = mapping match {
    case EnumMapping.ByName => decoderByName(ctx)
    case EnumMapping.LegacyPositional => decoderByPosition(ctx)
  }

  private def decoderByPosition[T](ctx: magnolia1.SealedTrait[Decoder, T]): Decoder[T] = new Decoder[T] {
    override def decode(schema: Schema): Any => T = {
      require(schema.getType == Schema.Type.ENUM)
      val typeForSymbol: Map[GenericData.EnumSymbol, SealedTrait.Subtype[Decoder, T, _]] =
        ctx.subtypes.sortBy(_.index).sorted(EnumOrdering).zipWithIndex.map { (st, i) =>
          val enumSymbol = GenericData.get.createEnum(schema.getEnumSymbols.get(i), schema).asInstanceOf[GenericData.EnumSymbol]
          enumSymbol -> st
        }.toMap

      { case value: GenericData.EnumSymbol =>
        val symtype = typeForSymbol(value)
        val tc = symtype.typeclass
        tc.decode(value.getSchema)(value)
      }
    }
  }

  private def decoderByName[T](ctx: magnolia1.SealedTrait[Decoder, T]): Decoder[T] = new Decoder[T] {
    // Found once, because some callers prepare for every message. Transient, because it can be found again.
    @transient private lazy val cases = EnumSymbols.cases(ctx)

    override def decode(schema: Schema): Any => T = {
      EnumSymbols.requireSymbols(cases, schema)
      // All names, not only those in this schema: a record of another version of the schema can have others.
      val decoderForSymbol: Map[String, Any => T] = cases.flatMap { enumCase =>
        val decode = enumCase.subtype.typeclass.decode(schema)
        enumCase.symbols.map(_ -> decode)
      }.toMap

      {
        case value: GenericData.EnumSymbol =>
          val decode = decoderForSymbol.getOrElse(value.toString, throw new Avro4sDecodingException(
            s"${ctx.typeInfo.full} has no case for the symbol $value. Its cases are ${cases.map(_.name).mkString(", ")}", value))
          decode(value)
        case value => throw new Avro4sDecodingException(s"The value $value is not an enum symbol, as ${ctx.typeInfo.full} needs", value)
      }
    }
  }
}
