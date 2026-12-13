package com.sksamuel.avro4s

import com.sksamuel.avro4s.typeutils.{Annotations, EnumOrdering, Names}
import magnolia1.{CaseClass, Derivation, SealedTrait}
import org.apache.avro.Schema
import org.apache.avro.generic.{GenericData, GenericEnumSymbol}
import org.apache.avro.io.{Encoder => AvroEncoder}
import org.apache.avro.specific.SpecificData

import scala.annotation.implicitNotFound
import scala.compiletime.summonInline
import scala.deriving.Mirror
import scala.jdk.CollectionConverters.*

/**
  * A codec with the [[EnumMapping]] that you choose, for a sealed trait of case objects, or for a Scala 3
  * enum whose cases have no parentheses. The derived codecs of avro4s 5.x are
  * [[EnumMapping.LegacyPositional]].
  *
  * {{{
  * enum Size { case Small, Large }
  *
  * object Size {
  *   given Codec[Size] = EnumCodec(EnumMapping.ByName)
  * }
  * }}}
  *
  * In the companion object, the codec is used for every `Size` that is read or written, also inside other
  * types. Anywhere else, it has to be imported with `.given` in each file that derives a codec of a type
  * with a `Size` in it. Where it is not, the derived codec is used instead, without an error.
  *
  * The enum itself must not say `derives Encoder` or `derives Decoder` too: from Scala 3.7, those go
  * before the codec. If a sealed trait extends another one, each of them needs its own codec.
  */
final class EnumCodec[T](mapping: EnumMapping, deriveCases: () => EnumCodec.Cases[T]) extends Codec[T] {

  // Derived when it is first needed, and not serialized: Java would serialize a value of a Scala 3 enum with
  // all its members, and some may not be serializable. Built in a method, so that `deriveCases` stays after
  // the lazy val has run: Scala sets a field to null that only a lazy val reads.
  @transient private lazy val enumCases: EnumCodec.Cases[T] = newCases
  private def newCases: EnumCodec.Cases[T] = deriveCases()

  // Checked once, and only by name: by position, the names do not matter. Transient, like the values in it.
  @transient private lazy val byName: Seq[(T, Seq[String])] = {
    val symbols = enumCases.cases.flatMap(_._2.distinct)
    val ambiguous = symbols.diff(symbols.distinct).distinct
    if (ambiguous.nonEmpty)
      throw new Avro4sConfigurationException(
        s"More than one case of ${enumCases.name} has the name or the alias ${ambiguous.mkString(", ")}")
    enumCases.cases
  }

  /** The table of the mapping: each case with the symbols that stand for it. */
  private def table(schema: Schema): Seq[(T, Seq[String])] = {
    if (schema.getType != Schema.Type.ENUM)
      throw new Avro4sConfigurationException(s"The schema of an enum must be an enum, but it is $schema")
    mapping match {
      case EnumMapping.ByName => byName
      case EnumMapping.LegacyPositional =>
        enumCases.cases.zipWithIndex.map { case ((value, _), i) => value -> Seq(schema.getEnumSymbols.get(i)) }
    }
  }

  override def encode(schema: Schema): T => AnyRef = {
    val cases = table(schema)
    // Each case is an object, so it is found by identity. Objects of an enum can be equal to each other.
    val written = new java.util.IdentityHashMap[Any, AnyRef]()
    for ((value, names) <- cases) {
      // The name, if the schema has it, and else the first symbol there that is an alias. The aliases have no
      // order of their own: the compiler can give annotations in another order than the source.
      val symbol = names.headOption.filter(schema.hasEnumSymbol).orElse(schema.getEnumSymbols.asScala.find(names.contains))
      symbol.foreach(symbol => written.put(value, GenericData.get.createEnum(symbol, schema)))
    }

    new PreparedEnumEncoder[T](this, schema, value => {
      val symbol = written.get(value)
      if (symbol != null) symbol
      else cases.collectFirst { case (other, names) if isSame(other, value) => names.head } match {
        case Some(name) =>
          throw new Avro4sEncodingException(s"${schema.getFullName} has no symbol $name. Its symbols are ${schema.getEnumSymbols}. " +
            "Add the symbol to the schema, or add @AvroAlias with one of its symbols to the case")
        // For example a copy of a case object that is not top-level, from Java deserialization.
        case None => throw new Avro4sEncodingException(s"$value is not one of the objects of ${enumCases.name}")
      }
    })
  }

  private def isSame(a: Any, b: Any): Boolean = a.asInstanceOf[AnyRef] eq b.asInstanceOf[AnyRef]

  // Writes the ordinal of the symbol that `encode` gives, as Avro's generic writer does. In a union, the branch
  // is the one with the name of the enum, as for that symbol.
  override def directWriter(schema: Schema): DirectWriter[T] = new EnumCodecDirectWriter(this, schema)

  // Reads the index and decodes the shared symbol of that index, as Avro's fast reader gives it.
  override def directReader(schema: Schema): DirectReader[T] =
    if (DirectReader.isPlain(schema, Schema.Type.ENUM)) new decoders.EnumDirectReader[T](schema, decode(schema))
    else super.directReader(schema)

  override def decode(schema: Schema): Any => T = {
    // By name, all symbols, and not only those in this schema: a record of another version of it can have others.
    val caseOf: Map[String, T] = table(schema).flatMap((value, names) => names.map(_ -> value)).toMap

    new PreparedEnumDecoder[T](this, schema, value => caseOf.getOrElse(symbolOf(value), throw unknown(value, caseOf)))
  }

  /**
    * The symbol that a value stands for. A specific record has enums of Java in it, whose constants have the
    * names that Avro gives the symbols: `default$` for `default`, a word of Java. Those that older versions of
    * Avro generated are not a GenericEnumSymbol.
    */
  private def symbolOf(value: Any): String = {
    val name = value match {
      case constant: java.lang.Enum[?] => constant.name
      case symbol: GenericEnumSymbol[?] => symbol.toString
      case _ => throw new Avro4sDecodingException(s"The value $value is not an enum symbol, as ${enumCases.name} needs", value)
    }
    if (name.endsWith("$") && SpecificData.RESERVED_WORDS.contains(name.init)) name.init else name
  }

  private def unknown(value: Any, caseOf: Map[String, T]): Avro4sException = {
    // All symbols of the enum that the value is one of.
    val symbols = value match {
      case constant: java.lang.Enum[?] => constant.getDeclaringClass.getEnumConstants.toSeq.map(symbolOf)
      case symbol: GenericEnumSymbol[?] => symbol.getSchema.getEnumSymbols.asScala.toSeq
    }
    val message = s"${enumCases.name} has no case for the symbol ${symbolOf(value)}"
    val names = enumCases.cases.map(_._2.head).mkString(", ")
    // An alias does not help by position, where the names do not matter.
    val remedy = mapping match {
      case EnumMapping.ByName => "Add an @AvroAlias to them"
      case EnumMapping.LegacyPositional => "Prepare the decoder with the schema that the data was written with"
    }
    if (symbols.exists(caseOf.contains)) new Avro4sDecodingException(s"$message. Its cases are $names", value)
    else new UnfitEnumException(s"$message, and for none of the symbols ${symbols.mkString("[", ", ", "]")}. Its cases are $names. $remedy")
  }
}

object EnumCodec {

  // The function captures nothing, so it can be serialized. Its own method also keeps large enums in the
  // limits of the JVM.
  inline def apply[T](mapping: EnumMapping)(using Mirror.SumOf[T]): EnumCodec[T] =
    new EnumCodec(mapping, () => Cases.derivedMirrorSum[T](summonInline[Mirror.SumOf[T]]))

  /**
    * The cases of an enum, each with its name and its aliases, in the order of the derived codecs. That is the
    * order of the derived schema, but in an enum that extends `java.lang.Enum` only the codecs follow
    * `@AvroSortPriority`. The name of a case is its `@AvroName`, if it has one.
    *
    */
  @implicitNotFound("EnumCodec is for a sealed trait of case objects, or a Scala 3 enum whose cases have no parameters. A case has a parameter of type ${T}")
  final class Cases[T] private (private[avro4s] val name: String, private[avro4s] val cases: Seq[(T, Seq[String])])

  object Cases extends Derivation[Cases] {
    override def join[T](ctx: CaseClass[Cases, T]): Cases[T] = {
      val value = ctx.rawConstruct(Nil)
      // A case of an enum is an object. A case class without parameters makes a new value each time.
      if (value.asInstanceOf[AnyRef] ne ctx.rawConstruct(Nil).asInstanceOf[AnyRef])
        throw new Avro4sConfigurationException(
          s"${ctx.typeInfo.full} is not an object. An enum codec is for case objects, and for cases of a Scala 3 enum without parentheses")
      val annotations = Annotations(ctx.annotations)
      new Cases(ctx.typeInfo.full, Seq(value -> (Names(ctx.typeInfo, annotations).name +: annotations.aliases)))
    }

    override def split[T](ctx: SealedTrait[Cases, T]): Cases[T] =
      new Cases(ctx.typeInfo.full, ctx.subtypes.toSeq.sortBy(_.index).sorted(EnumOrdering).flatMap(_.typeclass.cases))
  }
}

// A prepared lookup holds Avro EnumSymbols and possibly non-serializable Scala
// enum members. Keep only the codec and schema in the object stream. Rebuild
// once on deserialization, preserving eager validation and lazy subtype decoding.
private[avro4s] final class PreparedEnumEncoder[T](owner: Encoder[T], schema: Schema,
                                                  @transient private val encode: T => AnyRef)
  extends (T => AnyRef) with Serializable {
  override def apply(value: T): AnyRef = encode(value)
  private def readResolve(): AnyRef = owner.encode(schema)
}

private[avro4s] final class PreparedEnumDecoder[T](owner: Decoder[T], schema: Schema,
                                                  @transient private val decode: Any => T)
  extends (Any => T) with Serializable {
  override def apply(value: Any): T = decode(value)
  private def readResolve(): AnyRef = owner.decode(schema)
}

/** See [[EnumCodec.directWriter]]. */
private final class EnumCodecDirectWriter[T](codec: EnumCodec[T], schema: Schema) extends NamedDirectWriter[T](schema.getFullName) {
  // Prepared now, so that its errors come now. The symbols in it cannot be serialized, so a copy prepares it
  // again. Built in a method, see GenericFallbackWriter.
  @transient private lazy val encodeT: T => AnyRef = newEncode
  private def newEncode: T => AnyRef = codec.encode(schema)
  encodeT

  override def write(value: T, out: AvroEncoder): Unit = out.writeEnum(schema.getEnumOrdinal(encodeT(value).toString))
}

/**
  * A schema has no symbol for any of the cases of an enum. So the enum does not fit the data. The default of
  * a field around it must not hide that: every value would be the default.
  */
private[avro4s] final class UnfitEnumException(message: String) extends Avro4sConfigurationException(message)
