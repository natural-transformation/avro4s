package com.sksamuel.avro4s

import org.apache.avro.Schema
import org.apache.avro.io.{Decoder => AvroDecoder}

/** Recovery for a present field that failed to decode. Missing fields are unaffected. */
enum DecodingPolicy {
  /** Preserve the 5.x Scala default fallback. */
  case Compatible
  /** Propagate configuration errors. Also report failed conversions between
    * incompatible writer and reader field types when both schemas are available.
    */
  case RejectConfigurationErrors
  /** Report all conversion failures, including invalid nulls for Boolean and Byte. */
  case Strict

  private[avro4s] def rejects(error: Throwable): Boolean =
    this == Strict || this == RejectConfigurationErrors && error.isInstanceOf[Avro4sConfigurationException]
}

/** A call-local policy, so already-derived nested codecs need no rederivation. */
private[avro4s] object StrictDecoding {
  private val active = new ThreadLocal[DecodingPolicy]
  def current: DecodingPolicy = {
    val policy = active.get()
    if (policy == null) DecodingPolicy.Compatible else policy
  }
  def enabled: Boolean = current == DecodingPolicy.Strict

  inline def apply[A](inline body: A): A = withPolicy(DecodingPolicy.Strict)(body)

  inline def withPolicy[A](policy: DecodingPolicy)(inline body: A): A = {
    val previous = active.get()
    val next = if (policy == DecodingPolicy.Compatible) null else policy
    val changed = previous != next
    if (changed) active.set(next)
    // Restore the entry instead of removing it on every read. Only policy
    // constants and null can remain here, never a schema or a decoder.
    try body finally if (changed) active.set(previous)
  }
}

private final class StrictDecoder[T](underlying: Decoder[T], policy: DecodingPolicy)
  extends Decoder.Delegating[T](underlying) {
  // A nested wrapper must never relax a strict caller's policy.
  private inline def scoped[A](inline body: A): A =
    if (StrictDecoding.enabled) body else StrictDecoding.withPolicy(policy)(body)

  override def decode(schema: Schema): Any => T = {
    val decode = scoped(underlying.decode(schema))
    value => scoped(decode(value))
  }

  override private[avro4s] def decodeRaw(field: decoders.FieldSchemas.RawField): Any => T = {
    val decode = scoped(underlying.decodeRaw(field))
    value => scoped(decode(value))
  }

  override def directReader(schema: Schema): DirectReader[T] = {
    val reader = scoped(underlying.directReader(schema))
    new DirectReader[T] {
      override def read(in: AvroDecoder): T = scoped(reader.read(in))
    }
  }
}
