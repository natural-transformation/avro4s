package com.sksamuel.avro4s

import org.apache.avro.Schema
import org.apache.avro.io.{Decoder => AvroDecoder}

/** A call-local policy, so already-derived nested codecs need no rederivation. */
private[avro4s] object StrictDecoding {
  private val active = new ThreadLocal[java.lang.Boolean]
  def enabled: Boolean = active.get() == java.lang.Boolean.TRUE

  def apply[A](body: => A): A =
    if (enabled) body
    else {
      active.set(java.lang.Boolean.TRUE)
      try body finally active.remove()
    }
}

private final class StrictDecoder[T](underlying: Decoder[T]) extends Decoder[T] {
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
