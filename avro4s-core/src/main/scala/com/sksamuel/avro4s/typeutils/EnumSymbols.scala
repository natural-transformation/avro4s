package com.sksamuel.avro4s.typeutils

import com.sksamuel.avro4s.{Avro4sConfigurationException, AvroName}
import magnolia1.SealedTrait
import org.apache.avro.Schema
import org.apache.avro.specific.SpecificData

import scala.jdk.CollectionConverters.*

/** A case object of a sealed trait, or a case of a Scala 3 enum, with the symbols that stand for it. */
private[avro4s] final case class EnumCase[F[_], T](subtype: SealedTrait.Subtype[F, T, ?], name: String, aliases: Seq[String]) {

  def symbols: Seq[String] = name +: aliases

  /**
    * The symbol to write in a schema: the name, or else the first symbol there that is an alias. The
    * aliases have no order of their own: the compiler can give annotations in another order than the source.
    */
  def symbolIn(schema: Schema): Option[String] =
    if (schema.hasEnumSymbol(name)) Some(name) else schema.getEnumSymbols.asScala.find(aliases.contains)
}

private[avro4s] object EnumSymbols {

  /** Each case with the symbol of its name, in the order of the derived schema. */
  def names[F[_], T](ctx: SealedTrait[F, T]): Seq[(SealedTrait.Subtype[F, T, ?], String)] = {

    val names = Names(ctx.typeInfo, Annotations(ctx.annotations))

    // It currently appears (magnolia1, v 1) that all the enum elements carry the same annotation set
    // as the enumeration symbol itself, which leads to name clash in the generated schema.
    // For now I'm disabling AvroName annotation interpretation of the symbols
    // if its name equals to the whole enumeration name.
    // Annotations that are attached to the enum elements are not visible here.
    // Looks like we need to have a look into either Magnolia or Scala 3.
    ctx.subtypes.toSeq.sortBy(_.index).sorted(EnumOrdering).map { st =>
      st -> Names(
        st.typeInfo,
        Annotations(
          st.annotations.filter {
            case an: AvroName => an.name != names.name
            case _ => true
          }
        )
      ).name
    }
  }

  /**
    * Each case with its name and its aliases. No symbol can stand for two cases.
    *
    * A case can have an `@AvroName` that the derived schema ignores, because it is the name of the enum
    * too. Then the symbol that the derived schema has for the case counts as an alias, unless another case
    * has that name. (With two cases of one name there is no derived schema, so it wrote no data.)
    */
  def cases[F[_], T](ctx: SealedTrait[F, T]): Seq[EnumCase[F, T]] = {
    val derivedNames = names(ctx)
    val ownNames = derivedNames.map((st, _) => Names(st.typeInfo, Annotations(st.annotations)).name)
    val cases = derivedNames.zip(ownNames).map { case ((st, derivedName), name) =>
      val aliases = Annotations(st.annotations).aliases
      EnumCase(st, name, if (ownNames.contains(derivedName)) aliases else aliases :+ derivedName)
    }
    val symbols = cases.flatMap(_.symbols.distinct)
    val ambiguous = symbols.diff(symbols.distinct).distinct
    if (ambiguous.nonEmpty)
      throw new Avro4sConfigurationException(
        s"More than one case of ${ctx.typeInfo.full} has the name or the alias ${ambiguous.mkString(", ")}")
    cases
  }

  /** A symbol, and the name that Avro gives it in an enum of Java if it is a word of Java: `default$` for `default`. */
  def spellings(symbol: String): Seq[String] =
    if (SpecificData.RESERVED_WORDS.contains(symbol)) Seq(symbol, symbol + "$") else Seq(symbol)

  def requireEnum(schema: Schema): Unit =
    if (schema.getType != Schema.Type.ENUM)
      throw new Avro4sConfigurationException(s"The schema of an enum must be an enum, but it is $schema")

  /** False when a schema has no symbol for any of the cases. Then it is not a schema of this enum at all. */
  def fits(cases: Seq[EnumCase[?, ?]], schema: Schema): Boolean = cases.exists(_.symbolIn(schema).isDefined)
}
