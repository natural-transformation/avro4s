package com.sksamuel.avro4s

import org.apache.avro.Schema

// Enum symbols and decimal conversions cannot be serialized. Preserve eager
// validation and rebuild the captured state once when reading a saved function.
private[avro4s] final class PreparedEncodeFunction[T](owner: Encoder[T], schema: Schema,
                                                     @transient private val encode: T => AnyRef)
  extends (T => AnyRef) with Serializable {
  override def apply(value: T): AnyRef = encode(value)
  private def readResolve(): AnyRef = owner.encode(schema)
}

/**
  * An [[Encoder]] that prepares `encoder` for one schema instance once, and returns that
  * function whenever it is asked for exactly this instance. Any other schema is prepared
  * as usual and not kept.
  *
  * Preparation walks the whole codec graph and allocates far more than encoding one
  * value. The Kafka serde uses one wrapper for successive messages and prepares
  * a separate function for each overlapping call.
  *
  * The key is the identity (`eq`) of the schema instance, so a hit can never return a
  * function that was prepared for a different schema. The function is
  * transient: after Java deserialization it is prepared again on first use. The lazy val
  * is thread-safe and keeps no failed result.
  *
  * The direct writer follows the same rule. Binary and data streams ask for it instead
  * of the encode function, so an owner whose streams take the direct path prepares the
  * direct writer once, and the encode function not at all. JSON streams still ask for
  * the encode function. Each of the two is prepared at most once per wrapper.
  */
private[avro4s] final class PreparedEncoder[T](encoder: Encoder[T], schema: Schema) extends Encoder[T] {
  override private[avro4s] def isUnionEncoder: Boolean = encoder.isUnionEncoder
  override private[avro4s] def unionEncoding: Encoder.UnionType = encoder.unionEncoding

  @transient private lazy val prepared: T => AnyRef = encoder.encode(schema)

  // Same rules as `prepared`: transient, lazy, keyed by schema identity, and a failed
  // preparation is not kept, so the next call prepares again.
  @transient private lazy val preparedDirect: DirectWriter[T] = encoder.directWriter(schema)

  override def encode(other: Schema): T => AnyRef =
    if (other eq schema) prepared else encoder.encode(other)

  override def directWriter(other: Schema): DirectWriter[T] =
    if (other eq schema) preparedDirect else encoder.directWriter(other)
}
