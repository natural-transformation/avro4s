package com.sksamuel.avro4s.schemas

import com.sksamuel.avro4s.{AvroName, SchemaFor}
import com.sksamuel.avro4s.typeutils.{Annotations, EnumOrdering, Names}
import magnolia1.SealedTrait
import org.apache.avro.{Schema, SchemaBuilder}
import com.sksamuel.avro4s.CustomDefaults

object SealedTraits {
  private[schemas] def schemaFor[T](ctx: SealedTrait[SchemaFor, T]): SchemaFor[T] = new SchemaFor[T] {
    override val schema: Schema = SealedTraits.schema(ctx)

    override private[avro4s] def enumDefault(value: T): Option[com.sksamuel.avro4s.CustomUnionWithEnumDefault] = {
      com.sksamuel.avro4s.encoders.SubtypeDispatch.checkEnumValue(ctx, value)
      val cases = ctx.subtypes.sortBy(_.index).sorted(EnumOrdering)
      val i = cases.indexWhere(_.cast.isDefinedAt(value))
      if (i < 0) None
      else Some(com.sksamuel.avro4s.CustomUnionWithEnumDefault(schema.getName, cases(i).typeInfo.short, schema.getEnumSymbols.get(i)))
    }
  }

  def schema[T](ctx: SealedTrait[SchemaFor, T]): Schema = {

    val names = Names(ctx.typeInfo, Annotations(ctx.annotations))

    // It currently appears (magnolia1, v 1) that all the enum elements carry the same annotation set
    // as the enumeration symbol itself, which leads to name clash in the generated schema. 
    // For now I'm disabling AvroName annotation interpretation of the symbols
    // if its name equals to the whole enumeration name.
    // Annotaions that are attached to the enum elements are not visible here.
    // Looks lilke we ned to have a look into either Magnolia or Scala 3.
    val ordered = ctx.subtypes.sortBy(_.index).sorted(EnumOrdering)
    val symbols = ordered.map { st =>
      Names(
        st.typeInfo,
        Annotations(
          st.annotations.filter {
            case an: AvroName => an.name != names.name
            case _ => true
          }
        )
      ).name
    }

    val default = CustomDefaults.sealedTraitEnumDefaultValue(ctx).map { name =>
      symbols(ordered.indexWhere(_.typeInfo.short == name))
    }

    // SchemaBuilder.enumeration creates a name context with all eight primitive
    // schemas on every call. Schema.createEnum is what the builder calls in the end,
    // here with no doc, aliases or props, so the schema is the same.
    // The builder's extra name check ("Can't redefine") only rejects primitive type
    // names, and Schema.createEnum already rejects those with the same exception as before.
    Schema.createEnum(names.name, null, names.namespace, java.util.Arrays.asList(symbols*), default.orNull)
  }
}
