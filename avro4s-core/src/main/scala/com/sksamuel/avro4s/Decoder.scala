package com.sksamuel.avro4s

import com.sksamuel.avro4s.decoders.{ByteDecoders, CollectionDecoders, EitherDecoders, MagnoliaDerivedDecoder, OptionDecoders, PrimitiveDecoders, StringDecoders, TemporalDecoders}
import org.apache.avro.Schema

/**
  * A [[Decoder]] is used to convert an Avro value, such as a GenericRecord,
  * SpecificRecord, GenericFixed, EnumSymbol, or a basic type, into a
  * specified Scala type.
  *
  * For example, a Decoder[String] would convert an input into a plain Java String.
  *
  * Another example, a decoder for Option[String] would handle inputs of null
  * by emitting a None, and a non-null input by emitting a String wrapped in a Some.
  */
trait Decoder[T] extends Serializable {
  self =>

  def decode(schema: Schema): Any => T

  // A raw record still carries its writer schema. An Either may need the
  // original branch identity even when adapting a child changes its storage.
  private[avro4s] def decodeRaw(field: decoders.FieldSchemas.RawField): Any => T =
    if (isTextDecoder) decoders.StringDecoder.rawText(field, decode(field.schema))
    else field.decodeAlternatives(decode)
  private[avro4s] def unionDecoding: Encoder.UnionType = Encoder.UnionType.Other

  // Wrapping a text decoder in an Option changes its union shape, but
  // decimal bytes must still be kept distinct from UTF-8.
  private[avro4s] def isTextDecoder: Boolean = unionDecoding == Encoder.UnionType.Text

  // Only derived sealed-record unions opt into the expanded right side of Either.
  private[avro4s] def isUnionDecoder: Boolean = false

  // For manually constructed Magnolia contexts without compiled field types.
  // A mapped decoder can change the result type, so it must not forward this.
  private[avro4s] def isOptionDecoder: Boolean = false

  /**
    * Reject present record fields that cannot be decoded instead of replacing them with
    * Scala defaults. Missing fields still use defaults. Applies to nested records for
    * this decode call, on both generic and direct paths; the original decoder is unchanged.
    * Explicit null Boolean and Byte values also fail instead of becoming false or zero.
    */
  final def strict: Decoder[T] = withPolicy(DecodingPolicy.Strict)

  /** Apply a recovery policy to this read and its nested decoders. A wrapper
    * never weakens an existing stricter policy.
    */
  final def withPolicy(policy: DecodingPolicy): Decoder[T] =
    if (policy == DecodingPolicy.Compatible) self else new StrictDecoder[T](self, policy)

  /**
    * The value of a record field of this type that the data does not have at all, for example
    * None for an Option. Most types have no such value.
    */
  private[avro4s] def absentValue: Option[() => T] = None

  /**
    * Prepares a [[DirectReader]] that reads T straight from Avro binary data
    * written with exactly this schema, without building generic Avro objects.
    *
    * Contract: the reader returns what `decode(schema)` returns for the generic value
    * Avro's reader builds from the same bytes, and preparing it fails with the same
    * exception as `decode(schema)`. When the writer schema equals the reader schema, the
    * input streams call this and not `decode`, just as often. See [[DirectReader]].
    * Like `decode`, every call prepares anew: the built-in decoders keep nothing prepared.
    *
    * The default reads the generic Avro value of this datum and applies
    * [[decode]], so custom decoders keep working unchanged. Built-in decoders
    * override it to skip the generic objects.
    */
  def directReader(schema: Schema): DirectReader[T] = DirectReader.fallback(this, schema)

  final def map[U](f: T => U): Decoder[U] = new Decoder[U] {
    override private[avro4s] def isUnionDecoder: Boolean = self.isUnionDecoder
    override private[avro4s] def unionDecoding: Encoder.UnionType = self.unionDecoding
    override private[avro4s] def isTextDecoder: Boolean = self.isTextDecoder
    override private[avro4s] def decodeRaw(field: decoders.FieldSchemas.RawField): Any => U =
      self.decodeRaw(field).andThen(f)

    override def decode(schema: Schema): Any => U = {
      val decodeT = self.decode(schema)
      input => f(decodeT(input))
    }

    override private[avro4s] def absentValue: Option[() => U] = self.absentValue.map(value => () => f(value()))

    // Read T directly, then apply f to the result.
    override def directReader(schema: Schema): DirectReader[U] =
      DirectReader.mapped(self.directReader(schema), f)
  }
}

object Decoder
  extends PrimitiveDecoders
    with BigDecimalDecoders
    with ByteDecoders
    with CollectionDecoders
    with EitherDecoders
    with OptionDecoders
    with StringDecoders
    with TemporalDecoders
    with MagnoliaDerivedDecoder {

  /**
    * Base for a decorator that preserves union and missing-field behavior.
    * Override decode and call super.decode to add behavior. The default direct
    * reader calls the decorated decode function too.
    */
  class Delegating[T](underlying: Decoder[T]) extends Decoder[T] {
    override def decode(schema: Schema): Any => T = underlying.decode(schema)
    override private[avro4s] def unionDecoding: Encoder.UnionType = underlying.unionDecoding
    override private[avro4s] def isTextDecoder: Boolean = underlying.isTextDecoder
    override private[avro4s] def isUnionDecoder: Boolean = underlying.isUnionDecoder
    override private[avro4s] def isOptionDecoder: Boolean = underlying.isOptionDecoder
    override private[avro4s] def absentValue: Option[() => T] = underlying.absentValue
  }

  // Magnolia calls join inline with the concrete product type. The JVM
  // accessor can erase this distinction, e.g. for an AnyVal wrapping Option.
  override inline def join[T](ctx: magnolia1.CaseClass[Decoder, T]): Decoder[T] =
    decoders.RecordDecoder.derived(ctx, decoders.TransientTypes.flags[T])

  def apply[T](using decoder: Decoder[T]): Decoder[T] = decoder
}
