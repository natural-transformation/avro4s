package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.file.{DataFileReader, DataFileWriter, SeekableByteArrayInput}
import org.apache.avro.generic.GenericDatumReader
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.time.{Instant, LocalDate, LocalDateTime, LocalTime}
import java.util.UUID
import scala.jdk.CollectionConverters.*

class DataFileScalarEncoderTest extends AnyFunSuite with Matchers {
  private def read(bytes: Array[Byte]): List[Any] = {
    val reader = new DataFileReader[Any](new SeekableByteArrayInput(bytes), new GenericDatumReader[Any]())
    try reader.iterator().asScala.toList finally reader.close()
  }

  private def encoded[T: SchemaFor: Encoder: Decoder](values: T*): Unit = {
    val schema = AvroSchema[T]
    val bytes = new ByteArrayOutputStream()
    val output = AvroOutputStream.data[T].to(bytes).build()
    try values.foreach(output.write) finally output.close()
    val encode = Encoder[T].encode(schema)
    read(bytes.toByteArray).map(_.toString) shouldBe values.map(value => encode(value).toString).toList
    val input = AvroInputStream.data[T].from(bytes.toByteArray).build(schema, schema)
    try input.iterator.toList shouldBe values.toList
    finally input.close()
  }

  test("data files encode UUIDs, dates and temporal values at the root") {
    encoded(UUID.fromString("123e4567-e89b-12d3-a456-426614174000"))
    encoded(Instant.parse("2026-12-11T12:34:56.123Z"))
    encoded(LocalDate.of(2026, 12, 11))
    encoded(LocalTime.of(12, 34, 56))
    encoded(LocalDateTime.of(2026, 12, 11, 12, 34, 56))
  }

  test("ordinary primitive data files keep their encoded values") {
    encoded(false, true)
    encoded(Int.MinValue, 0, Int.MaxValue)
    encoded(Long.MinValue, 0L, Long.MaxValue)
    encoded(-1.5f, 0.0f, 1.5f)
    encoded(-1.5d, 0.0d, 1.5d)
    encoded("", "hé日")
  }

  test("each scalar schema prepares its custom encoder once and uses it for every value") {
    val cases: List[(Schema.Type, AnyRef)] = List(
      Schema.Type.BOOLEAN -> java.lang.Boolean.TRUE,
      Schema.Type.INT -> Integer.valueOf(123),
      Schema.Type.LONG -> java.lang.Long.valueOf(123L),
      Schema.Type.FLOAT -> java.lang.Float.valueOf(1.5f),
      Schema.Type.DOUBLE -> java.lang.Double.valueOf(1.5d),
      Schema.Type.STRING -> "converted")
    for ((kind, datum) <- cases) {
      var preparations = 0
      var calls = 0
      val encoder = new Encoder[String] {
        def encode(schema: Schema): String => AnyRef = {
          schema.getType shouldBe kind
          preparations += 1
          _ => { calls += 1; datum }
        }
      }
      val bytes = new ByteArrayOutputStream()
      val output = AvroOutputStream.data(Schema.create(kind), encoder).to(bytes).build()
      preparations shouldBe 1
      output.write("first")
      output.write("second")
      output.close()
      calls shouldBe 2
      preparations shouldBe 1
      read(bytes.toByteArray).map(_.toString) shouldBe List.fill(2)(datum.toString)
    }
  }

  test("scalar encoding errors leave no record and preserve the original exception") {
    val failure = new IllegalArgumentException("cannot encode")
    val encoder = new Encoder[String] {
      def encode(schema: Schema): String => AnyRef = value =>
        if (value == "bad") throw failure else value.toUpperCase
    }
    val bytes = new ByteArrayOutputStream()
    val output = AvroOutputStream.data(Schema.create(Schema.Type.STRING), encoder).to(bytes).build()
    output.write("before")
    intercept[IllegalArgumentException](output.write("bad")) should be theSameInstanceAs failure
    output.write("after")
    output.close()
    read(bytes.toByteArray).map(_.toString) shouldBe List("BEFORE", "AFTER")
  }

  test("invalid generic scalar data still raises an append error and the stream remains usable") {
    val encoder = new Encoder[String] {
      def encode(schema: Schema): String => AnyRef = value => if (value == "bad") null else value
    }
    val bytes = new ByteArrayOutputStream()
    val output = AvroOutputStream.data(Schema.create(Schema.Type.STRING), encoder).to(bytes).build()
    output.write("before")
    intercept[DataFileWriter.AppendWriteException](output.write("bad"))
    output.write("after")
    output.close()
    read(bytes.toByteArray).map(_.toString) shouldBe List("before", "after")
  }
}
