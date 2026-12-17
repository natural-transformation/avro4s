package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.typeutils.EnumOrdering
import com.sksamuel.avro4s.{DirectWriter, Encoder, PreparedEncodeFunction}
import magnolia1.SealedTrait
import org.apache.avro.generic.GenericData
import org.apache.avro.Schema

object SealedTraits {
  def encoder[T](ctx: SealedTrait[Encoder, T]): Encoder[T] = new Encoder[T] {
    override def encode(schema: Schema): T => AnyRef = {
      val symbolForSubtype: Map[SealedTrait.Subtype[Encoder, T, _], AnyRef] = ctx.subtypes.sortBy(_.index).sorted(EnumOrdering).zipWithIndex.map {
        case (st, i) => st -> GenericData.get.createEnum(schema.getEnumSymbols.get(i), schema)
      }.toMap
      // The symbols in `choose` order, so a value maps to its symbol by array index.
      // The symbols are immutable and were already shared between values before.
      // Walking the array avoids the SubtypeValue and closure that `ctx.choose` allocates.
      val subtypes = SubtypeDispatch.subtypes(ctx)
      val symbols: Array[AnyRef] = subtypes.map(st => symbolForSubtype(st))
      new PreparedEncodeFunction[T](this, schema, value => symbols(SubtypeDispatch.enumIndexOf(ctx, subtypes, value)))
    }

    override def directWriter(schema: Schema): DirectWriter[T] = UnionDirectWriters.enumeration(ctx, schema)
  }
}
