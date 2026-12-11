package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.typeutils.{EnumOrdering, EnumSymbols}
import com.sksamuel.avro4s.{Avro4sEncodingException, Encoder, EnumMapping}
import magnolia1.SealedTrait
import org.apache.avro.generic.GenericData
import org.apache.avro.Schema

object SealedTraits {
  // The mapping of the derived encoders. In the next major version it becomes ByName.
  def encoder[T](ctx: SealedTrait[Encoder, T]): Encoder[T] = encoder(ctx, EnumMapping.LegacyPositional)

  private[avro4s] def encoder[T](ctx: SealedTrait[Encoder, T], mapping: EnumMapping): Encoder[T] = mapping match {
    case EnumMapping.ByName => encoderByName(ctx)
    case EnumMapping.LegacyPositional => encoderByPosition(ctx)
  }

  private def encoderByPosition[T](ctx: SealedTrait[Encoder, T]): Encoder[T] = new Encoder[T] {
    override def encode(schema: Schema): T => AnyRef = {
      val symbolForSubtype: Map[SealedTrait.Subtype[Encoder, T, _], AnyRef] = ctx.subtypes.sortBy(_.index).sorted(EnumOrdering).zipWithIndex.map {
        case (st, i) => st -> GenericData.get.createEnum(schema.getEnumSymbols.get(i), schema)
      }.toMap
      { (value: T) => ctx.choose(value) { st => symbolForSubtype(st.subtype) } }
    }
  }

  private def encoderByName[T](ctx: SealedTrait[Encoder, T]): Encoder[T] = new Encoder[T] {
    // Found once, because some callers prepare for every message. Transient, because it can be found again.
    @transient private lazy val cases = EnumSymbols.cases(ctx)

    override def encode(schema: Schema): T => AnyRef = {
      EnumSymbols.requireSymbols(cases, schema)
      val nameForSubtype: Map[SealedTrait.Subtype[Encoder, T, _], String] = cases.map(enumCase => enumCase.subtype -> enumCase.name).toMap
      val symbolForSubtype: Map[SealedTrait.Subtype[Encoder, T, _], AnyRef] = cases.flatMap { enumCase =>
        enumCase.symbolIn(schema).map(enumCase.subtype -> GenericData.get.createEnum(_, schema))
      }.toMap

      { (value: T) => ctx.choose(value) { st =>
        if (!st.subtype.isObject && hasParameters(value))
          throw new Avro4sEncodingException(s"$value has parameters, and a symbol of ${schema.getFullName} cannot hold them")
        symbolForSubtype.getOrElse(st.subtype, throw new Avro4sEncodingException(
          s"${schema.getFullName} has no symbol ${nameForSubtype(st.subtype)}. Its symbols are ${schema.getEnumSymbols}. " +
            "Add the symbol to the schema, or add @AvroAlias with one of its symbols to the case"))
      } }
    }

    // Magnolia says of no case of a Scala 3 enum that it is an object, and not which of them have parameters.
    private def hasParameters(value: Any): Boolean = value match {
      case product: Product => product.productArity > 0
      case _ => false
    }
  }
}
