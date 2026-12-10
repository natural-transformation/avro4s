package com.sksamuel.avro4s.schemas

import com.sksamuel.avro4s.SchemaFor
import com.sksamuel.avro4s.typeutils.{Annotations, EnumSymbols, Names}
import magnolia1.SealedTrait
import org.apache.avro.{Schema, SchemaBuilder}
import com.sksamuel.avro4s.CustomDefaults

object SealedTraits {
  def schema[T](ctx: SealedTrait[SchemaFor, T]): Schema = {

    val names = Names(ctx.typeInfo, Annotations(ctx.annotations))

    val symbols = EnumSymbols.derived(ctx).map(_._2)

    val builder = SchemaBuilder.enumeration(names.name).namespace(names.namespace)

    val builderWithDefault = CustomDefaults.sealedTraitEnumDefaultValue(ctx) match {
      case Some(default) => 
        builder.defaultSymbol(default)
      case None          => builder
    }

    builderWithDefault.symbols(symbols*)
    
  }
}