package com.sksamuel.avro4s.typeutils

import com.sksamuel.avro4s.{Avro4sConfigurationException, AvroName}
import magnolia1.SealedTrait
import org.apache.avro.Schema

import scala.jdk.CollectionConverters.*

/** Which enum symbol stands for which case object of a sealed trait, or case of a Scala 3 enum. */
private[avro4s] object EnumSymbols {

  /** Each case object with its symbol, in the order of the derived schema. */
  def derived[F[_], T](ctx: SealedTrait[F, T]): List[(SealedTrait.Subtype[F, T, ?], String)] = {

    val names = Names(ctx.typeInfo, Annotations(ctx.annotations))

    // It currently appears (magnolia1, v 1) that all the enum elements carry the same annotation set
    // as the enumeration symbol itself, which leads to name clash in the generated schema.
    // For now I'm disabling AvroName annotation interpretation of the symbols
    // if its name equals to the whole enumeration name.
    // Annotations that are attached to the enum elements are not visible here.
    // Looks like we need to have a look into either Magnolia or Scala 3.
    ctx.subtypes.toList.sortBy(_.index).sorted(EnumOrdering).map { st =>
      val annotations = Annotations(st.annotations.filter {
        case an: AvroName => an.name != names.name
        case _ => true
      })
      st -> Names(st.typeInfo, annotations).name
    }
  }
}

/** The symbols of one enum in any schema. Made once for each codec, because it has to read names and annotations. */
private[avro4s] final class EnumSymbols[F[_], T](ctx: SealedTrait[F, T]) {

  private val byName = EnumSymbols.derived(ctx)
  private val names = byName.map(_._2)

  // The cases of a Scala 3 enum also have the aliases of the enum itself. Those are not for symbols.
  private val aliases = byName.flatMap { (st, _) =>
    Annotations(st.annotations).aliases.diff(Annotations(ctx.annotations).aliases).filterNot(names.contains).map(st -> _)
  }

  // The names come last, so that they win in a map.
  private val namesAndAliases = aliases ++ byName

  /**
    * Each case object with its symbol in `schema`, which can be another version of the derived schema.
    *
    * A symbol is found by its name or by an alias, so the order of the symbols does not matter. A case
    * object can be without a symbol in the schema: its symbol is then one that the schema does not
    * have. Only when no name fits, the schema has names of its own, and the symbols are taken in their order.
    */
  def in(schema: Schema): List[(SealedTrait.Subtype[F, T, ?], String)] =
    // Case objects in different objects can have the same name. Then a name does not tell which.
    if (names.distinct == names && namesAndAliases.exists((_, symbol) => schema.hasEnumSymbol(symbol))) namesAndAliases
    else {
      val symbols = schema.getEnumSymbols.asScala
      if (symbols.size < names.size)
        throw new Avro4sConfigurationException(s"The symbols of $schema do not fit the case objects ${names.mkString(", ")}")
      byName.map(_._1).zip(symbols)
    }
}
