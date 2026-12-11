package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sConfigurationException, Avro4sDecodingException, Avro4sException, Decoder, EnumMapping}
import org.apache.avro.Schema
import com.sksamuel.avro4s.typeutils.{EnumOrdering, EnumSymbols}
import org.apache.avro.generic.{GenericData, GenericEnumSymbol}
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
      EnumSymbols.requireEnum(schema)
      // All names, not only those in this schema: a record of another version of the schema can have others.
      val decoderForSymbol: Map[String, (String, Any => T)] = cases.flatMap { enumCase =>
        val decode = enumCase.subtype.typeclass.decode(schema)
        enumCase.symbols.flatMap(symbol => EnumSymbols.spellings(symbol).map(_ -> (symbol, decode)))
      }.toMap

      { value =>
        val found = genericSymbol(value, schema)
        val (symbol, decode) = decoderForSymbol.getOrElse(found.toString, throw unknown(found))
        decode(if (found.toString == symbol) found else new GenericData.EnumSymbol(found.getSchema, symbol))
      }
    }

    // A specific record has enums of Java in it. The decoders of the cases only know the symbols of generic records.
    private def genericSymbol(value: Any, schema: Schema): GenericData.EnumSymbol = value match {
      case symbol: GenericData.EnumSymbol => symbol
      case symbol: GenericEnumSymbol[?] => new GenericData.EnumSymbol(symbol.getSchema, symbol.toString)
      // Older versions of Avro generated enums without that interface.
      case constant: java.lang.Enum[?] => new GenericData.EnumSymbol(schema, constant.name)
      case _ => throw new Avro4sDecodingException(s"The value $value is not an enum symbol, as ${ctx.typeInfo.full} needs", value)
    }

    private def unknown(value: GenericData.EnumSymbol): Avro4sException = {
      val schema = value.getSchema
      val message = s"${ctx.typeInfo.full} has no case for the symbol $value"
      if (EnumSymbols.fits(cases, schema))
        new Avro4sDecodingException(s"$message. Its cases are ${cases.map(_.name).mkString(", ")}", value)
      else new UnfitEnumException(
        s"$message, and for none of the symbols ${schema.getEnumSymbols} of ${schema.getFullName}. " +
          s"Its cases are ${cases.map(_.name).mkString(", ")}. Add an @AvroAlias to them")
    }
  }
}

/**
  * A schema has no symbol for any of the cases of an enum. So the enum does not fit the data. The default of
  * a field around it must not hide that: every value would be the default.
  */
private[decoders] final class UnfitEnumException(message: String) extends Avro4sConfigurationException(message)
