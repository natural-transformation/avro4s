package com.sksamuel.avro4s

import org.apache.avro.Schema
import org.apache.avro.io.{Decoder => AvroDecoder}

/** A call-local policy, so already-derived nested codecs need no rederivation. */
private[avro4s] object StrictDecoding {
  private val active = new ThreadLocal[java.lang.Boolean]
  def enabled: Boolean = active.get() == java.lang.Boolean.TRUE

  inline def apply[A](inline body: A): A = withPolicy(true)(body)

  inline def withPolicy[A](strict: Boolean)(inline body: A): A = {
    val previous = active.get()
    val next = if (strict) java.lang.Boolean.TRUE else null
    val changed = previous != next
    if (changed) active.set(next)
    // Reusing the entry avoids allocating one per strict read. Its only values are TRUE and null.
    try body finally if (changed) active.set(previous)
  }
}

private final class StrictDecoder[T](underlying: Decoder[T]) extends Decoder[T] {
  override private[avro4s] def isUnionDecoder: Boolean = underlying.isUnionDecoder
  override private[avro4s] def isOptionDecoder: Boolean = underlying.isOptionDecoder

  override def decode(schema: Schema): Any => T = {
    val decode = StrictDecoding(underlying.decode(schema))
    value => StrictDecoding(decode(value))
  }

  override private[avro4s] def absentValue: Option[() => T] = underlying.absentValue

  override def directReader(schema: Schema): DirectReader[T] = {
    val reader = StrictDecoding(underlying.directReader(schema))
    new DirectReader[T] {
      override def read(in: AvroDecoder): T = StrictDecoding(reader.read(in))
    }
  }
}
