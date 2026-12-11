package com.sksamuel.avro4s

import org.apache.avro.Schema

/**
  * An [[Encoder]] that prepares `encoder` for one schema instance once, and returns that
  * function whenever it is asked for exactly this instance. Any other schema is prepared
  * as usual and not kept.
  *
  * Preparation walks the whole codec graph and allocates far more than encoding one
  * value. An owner that builds a stream per message with one schema (like the Kafka
  * serde) keeps one of these, so it prepares once per owner instead of once per message.
  *
  * The key is the identity (`eq`) of the schema instance, so a hit can never return a
  * function that was prepared for a different schema. The function is shared by every
  * caller of the owner, like the function inside a [[ToRecord]]. The function is
  * transient: after Java deserialization it is prepared again on first use. The lazy val
  * is thread-safe and keeps no failed result.
  *
  * The direct writer follows the same rule. Binary and data streams ask for it instead
  * of the encode function, so an owner whose streams take the direct path prepares the
  * direct writer once, and the encode function not at all. JSON streams still ask for
  * the encode function. Each of the two is prepared at most once per wrapper.
  */
private[avro4s] final class PreparedEncoder[T](encoder: Encoder[T], schema: Schema) extends Encoder[T] {
  @transient private lazy val prepared: T => AnyRef = encoder.encode(schema)

  // Same rules as `prepared`: transient, lazy, keyed by schema identity, and a failed
  // preparation is not kept, so the next call prepares again.
  @transient private lazy val preparedDirect: DirectWriter[T] = encoder.directWriter(schema)

  override def encode(other: Schema): T => AnyRef =
    if (other eq schema) prepared else encoder.encode(other)

  override def directWriter(other: Schema): DirectWriter[T] =
    if (other eq schema) preparedDirect else encoder.directWriter(other)
}
