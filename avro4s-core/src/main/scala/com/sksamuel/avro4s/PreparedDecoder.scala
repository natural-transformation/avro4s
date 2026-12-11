package com.sksamuel.avro4s

import org.apache.avro.Schema

/**
  * A [[Decoder]] that prepares `decoder` for one schema instance once, and returns that
  * function whenever it is asked for exactly this instance. Any other schema is prepared
  * as usual and not kept.
  *
  * The [[Decoder]] counterpart of [[PreparedEncoder]], with the same key and rules.
  *
  * The direct reader follows the same rules, separately: it is prepared on the first
  * `directReader` call for this schema instance and kept; other schemas are prepared
  * as usual. Both are transient, so a deserialized wrapper prepares again, and a lazy
  * val keeps no failed result, so a failed preparation is tried again on the next call.
  */
private[avro4s] final class PreparedDecoder[T](decoder: Decoder[T], schema: Schema) extends Decoder[T] {
  @transient private lazy val prepared: Any => T = decoder.decode(schema)
  @transient private lazy val preparedDirect: DirectReader[T] = decoder.directReader(schema)

  override def decode(other: Schema): Any => T =
    if (other eq schema) prepared else decoder.decode(other)

  override def directReader(other: Schema): DirectReader[T] =
    if (other eq schema) preparedDirect else decoder.directReader(other)

  override private[avro4s] def absentValue: Option[() => T] = decoder.absentValue
}
