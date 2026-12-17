package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Decoder, DirectReader, GenericValueReader, PreparedDecodeFunction}
import org.apache.avro.io.{Decoder => AvroDecoder}
import org.apache.avro.Schema
import com.sksamuel.avro4s.typeutils.EnumOrdering
import org.apache.avro.generic.GenericData
import magnolia1.SealedTrait

object SealedTraits {

  def decoder[T](ctx: magnolia1.SealedTrait[Decoder, T]): Decoder[T] = new EnumDecoder[T] {
    override def decode(schema: Schema): Any => T = {
      require(schema.getType == Schema.Type.ENUM)
      val typeForSymbol: Map[GenericData.EnumSymbol, SealedTrait.Subtype[Decoder, T, _]] =
        ctx.subtypes.sortBy(_.index).sorted(EnumOrdering).zipWithIndex.map { (st, i) =>
          val enumSymbol = GenericData.get.createEnum(schema.getEnumSymbols.get(i), schema).asInstanceOf[GenericData.EnumSymbol]
          enumSymbol -> st
        }.toMap

      // One lookup per value finds both the subtype and its decoder prepared for `schema`.
      val decoderForSymbol: Map[GenericData.EnumSymbol, SymbolDecoder[T]] =
        typeForSymbol.map { (symbol, st) => symbol -> new SymbolDecoder[T](st, schema, symbol) }

      new PreparedDecodeFunction[T](this, schema, {
        case value: GenericData.EnumSymbol => decoderForSymbol(value).decode(value)
      })
    }
  }
}

private abstract class EnumDecoder[T] extends Decoder[T] {
  /**
    * Reads the enum index and passes the shared symbol object of that index to the
    * function `decode(schema)` prepares. That is the value Avro's fast reader returns
    * for the index, so the result, the failures (for example a symbol without a
    * subtype) and the preparation are exactly the generic path's.
    * Other schemas fall back to the generic path.
    */
  override def directReader(schema: Schema): DirectReader[T] =
    if (!DirectReader.isPlain(schema, Schema.Type.ENUM)) super.directReader(schema)
    else new EnumDirectReader[T](schema, decode(schema))
}

/** See [[EnumDecoder]]. EnumCodec uses it too. */
private[avro4s] final class EnumDirectReader[T](schema: Schema, decode: Any => T) extends DirectReader[T] {
  // Avro's fast reader shares one symbol object per enum value: GenericData.createEnum
  // for each symbol of the reader schema. Rebuild this array when a copy is read.
  @transient private val symbols: Array[AnyRef] = GenericValueReader.enumSymbols(schema)
  private def readResolve(): AnyRef = new EnumDirectReader[T](schema, decode)

  override def read(in: AvroDecoder): T = {
    val symbol = symbols(GenericValueReader.enumIndex(in, symbols.length))
    DirectReader.guard(decode(symbol))
  }
}

/**
  * Decodes the symbols of one subtype of a sealed trait enum, for the decoder by position.
  *
  * A symbol is decoded with its own schema: `typeclass.decode(value.getSchema)(value)`.
  * Preparing a derived decoder allocates arrays and closures. So this class prepares it
  * once for the schema the enum decoder was prepared with, and reuses that function when
  * a value carries the same schema object. That gives the same result for such a value.
  *
  * For a value with any other schema object the decoder is prepared anew, so a
  * custom subtype decoder sees the value's own schema.
  * Nothing is prepared before the first value of this subtype. So a subtype whose decoder
  * cannot be prepared, or whose object cannot be initialised, only fails the calls that
  * decode its own symbol. A lazy val keeps no failed result: each such call tries again.
  *
  * Most subtypes are case objects or Scala 3 enum cases decoded by avro4s's own derived
  * [[RecordDecoder]]. For an enum symbol that decoder ignores the schema and the symbol,
  * and returns the subtype's singleton instance. For a case object, the singleton is
  * decoded once here and returned for every value. This is not a cache of per-value
  * results: the answer for such a subtype is the same object for every symbol, like the
  * shared symbols that the enum encoder returns. Magnolia does not report the cases of a
  * Scala 3 enum as objects, so their prepared function runs for every value. Custom
  * decoders, and subclasses of RecordDecoder, also run for every value.
  */
private[decoders] final class SymbolDecoder[T](subtype: SealedTrait.Subtype[Decoder, T, _],
                                               schema: Schema,
                                               symbol: GenericData.EnumSymbol)
  extends Serializable {

  private lazy val prepared: Any => T = subtype.typeclass.decode(schema)

  // The singleton instance, or null when the subtype is not a derived case object.
  // A singleton is never null, so null safely means "not known".
  private lazy val singleton: Any =
    if (subtype.isObject && (subtype.typeclass.getClass eq classOf[RecordDecoder[?]])) prepared(symbol)
    else null

  def decode(value: GenericData.EnumSymbol): T = {
    // Read the lazy val once: each read is volatile.
    val known = singleton
    if (known != null) known.asInstanceOf[T]
    else if (value.getSchema eq schema) prepared(value)
    else subtype.typeclass.decode(value.getSchema)(value)
  }
}
