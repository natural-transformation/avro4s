package com.sksamuel.avro4s

import org.apache.avro.Schema

/** Rebuild non-serializable state as in [[PreparedEncodeFunction]]. */
private[avro4s] final class PreparedDecodeFunction[T](owner: Decoder[T], schema: Schema,
                                                     @transient private val decode: Any => T)
  extends (Any => T) with Serializable {
  override def apply(value: Any): T = decode(value)
  private def readResolve(): AnyRef = owner.decode(schema)
}

/**
  * A [[Decoder]] that prepares `decoder` once per policy for one schema instance, and returns
  * that function whenever it is asked for exactly this instance. Any other schema is prepared
  * as usual and not kept.
  *
  * Unlike an encoder, the prepared functions can capture strictness for lazy values.
  * A strict caller and a compatible caller must not initialize each other's caches.
  *
  * The direct reader follows the same rules, separately: it is prepared on the first
  * `directReader` call for this schema instance and kept; other schemas are prepared
  * as usual. Both are transient, so a deserialized wrapper prepares again, and a lazy
  * val keeps no failed result, so a failed preparation is tried again on the next call.
  */
private[avro4s] final class PreparedDecoder[T](decoder: Decoder[T], schema: Schema) extends Decoder[T] {
  private final class Readers {
    lazy val generic: Any => T = decoder.decode(schema)
    lazy val direct: DirectReader[T] = decoder.directReader(schema)
  }

  @transient private lazy val compatible = new Readers
  @transient private lazy val checked = new Readers
  @transient private lazy val strictReaders = new Readers

  private def readers: Readers = StrictDecoding.current match {
    case DecodingPolicy.Strict => strictReaders
    case DecodingPolicy.RejectConfigurationErrors => checked
    case DecodingPolicy.Compatible => compatible
  }

  override def decode(other: Schema): Any => T =
    if (other ne schema) decoder.decode(other) else readers.generic

  override def directReader(other: Schema): DirectReader[T] =
    if (other ne schema) decoder.directReader(other) else readers.direct

  override private[avro4s] def unionDecoding: Encoder.UnionType = decoder.unionDecoding
  override private[avro4s] def isTextDecoder: Boolean = decoder.isTextDecoder
  override private[avro4s] def decodeRaw(field: decoders.FieldSchemas.RawField): Any => T = decoder.decodeRaw(field)

  override private[avro4s] def absentValue: Option[() => T] = decoder.absentValue
  override private[avro4s] def isUnionDecoder: Boolean = decoder.isUnionDecoder
  override private[avro4s] def isOptionDecoder: Boolean = decoder.isOptionDecoder
}
