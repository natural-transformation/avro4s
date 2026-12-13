package com.sksamuel.avro4s

import org.apache.avro.Schema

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
  @transient private lazy val prepared: Any => T = decoder.decode(schema)
  @transient private lazy val preparedStrict: Any => T = decoder.decode(schema)
  @transient private lazy val preparedDirect: DirectReader[T] = decoder.directReader(schema)
  @transient private lazy val preparedDirectStrict: DirectReader[T] = decoder.directReader(schema)

  override def decode(other: Schema): Any => T =
    if (other ne schema) decoder.decode(other)
    else if (StrictDecoding.enabled) preparedStrict else prepared

  override def directReader(other: Schema): DirectReader[T] =
    if (other ne schema) decoder.directReader(other)
    else if (StrictDecoding.enabled) preparedDirectStrict else preparedDirect

  override private[avro4s] def absentValue: Option[() => T] = decoder.absentValue
  override private[avro4s] def isOptionDecoder: Boolean = decoder.isOptionDecoder
}
