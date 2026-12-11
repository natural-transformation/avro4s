package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroOutputStream, Encoder}
import org.apache.avro.Schema
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.io.EncoderFactory
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream

/**
  * Compares a binary stream with the generic path: `encode(schema)` and Avro's generic
  * writer. It uses the public API only, so a test built on it states what users see.
  */
trait StreamParity extends Matchers {

  /** How each write ended ("ok" or the class of its error), and all bytes that came out. */
  protected final case class Written(outcomes: Seq[String], bytes: Seq[Byte])

  /**
    * Writes the values one after the other to one stream, also after a failure, and
    * compares the outcome of every write and the bytes that are left in the output.
    */
  protected def streamsLikeGenericPath[T](encoder: Encoder[T], schema: Schema)(values: T*): Unit = {
    val expected = byGenericPath(encoder, schema)(values*)
    val actual = byStream(encoder, schema)(values*)
    // Long values make long texts, so the message shows only the start of each.
    def start(value: Any): String = value.toString.take(400)
    if (actual != expected)
      fail(s"values ${start(values)} with schema $schema: the stream wrote ${start(actual)} and the generic path ${start(expected)}")
  }

  protected def byStream[T](encoder: Encoder[T], schema: Schema)(values: T*): Written = {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[T](schema, encoder).to(out).build()
    val outcomes = values.map(value => outcome(stream.write(value)))
    stream.flush()
    Written(outcomes, out.toByteArray.toSeq)
  }

  protected def byGenericPath[T](encoder: Encoder[T], schema: Schema)(values: T*): Written = {
    val out = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(out, null)
    val writer = new GenericDatumWriter[Any](schema)
    val encode = encoder.encode(schema)
    val outcomes = values.map(value => outcome(writer.write(encode(value), binary)))
    binary.flush()
    Written(outcomes, out.toByteArray.toSeq)
  }

  private def outcome(write: => Unit): String =
    try { write; "ok" } catch { case e: Exception => e.getClass.getName }
}
