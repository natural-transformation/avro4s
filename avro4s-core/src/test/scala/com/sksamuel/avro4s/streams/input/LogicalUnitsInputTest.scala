package com.sksamuel.avro4s.streams.input

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.schemas.NanosOfTheDayLogicalType
import org.apache.avro.{LogicalTypes, Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.apache.avro.io.EncoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.nio.ByteBuffer
import java.time.{Instant, LocalDateTime, LocalTime}
import scala.util.Using

object LogicalUnitsInputTest {
  case class Clock(at: LocalDateTime, time: LocalTime)
}

class LogicalUnitsInputTest extends AnyFunSuite with Matchers {
  import LogicalUnitsInputTest.*

  private val rawDecoder: Decoder[Any] = new Decoder[Any] {
    def decode(schema: Schema): Any => Any = identity
  }
  private def longSchema = Schema.create(Schema.Type.LONG)
  private def millis = LogicalTypes.timestampMillis().addToSchema(longSchema)
  private def micros = LogicalTypes.timestampMicros().addToSchema(longSchema)
  private def decimal(scale: Int) = LogicalTypes.decimal(8, scale).addToSchema(Schema.create(Schema.Type.BYTES))
  private def parsed(schema: Schema): Schema = new Schema.Parser().parse(schema.toString)

  private def bytes(schema: Schema, value: Any, container: Boolean): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new GenericDatumWriter[Any](schema)
    if (container) {
      val file = new DataFileWriter[Any](writer).create(schema, out)
      file.append(value)
      file.close()
    } else {
      val encoder = EncoderFactory.get().binaryEncoder(out, null)
      writer.write(value, encoder)
      encoder.flush()
    }
    out.toByteArray
  }

  private def rejects(writer: Schema, reader: Schema, value: Any, path: Option[String] = None): Unit = {
    def check(input: => AvroInputStream[Any]): Unit = {
      val message = intercept[Avro4sConfigurationException](input).getMessage
      message should include("would be read wrong")
      path.foreach(name => message should include(s"writer field '$name'"))
    }
    val binary = bytes(writer, value, false)
    for (builder <- Seq(
      AvroInputStream.binary[Any](using rawDecoder).from(binary),
      AvroInputStream.binary[Any](using rawDecoder).from(new ByteArrayInputStream(binary)))) {
      check(builder.build(writer, reader))
    }
    // The error is raised before a JSON record is needed.
    check(AvroInputStream.json[Any](using rawDecoder).from(Array.emptyByteArray).build(writer, reader))
    val file = bytes(writer, value, true)
    check(AvroInputStream.data[Any](using rawDecoder).from(file).buildWithReaderSchema(reader))
    // The obsolete writer argument must not hide a mismatch with the file's actual header.
    check(AvroInputStream.data[Any](using rawDecoder).from(file).build(reader, reader))
  }

  test("binary and data streams reject timestamp, time and decimal unit changes at construction") {
    rejects(micros, millis, 1000000L)
    rejects(millis, micros, 1000L)
    rejects(LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT)),
      LogicalTypes.timeMicros().addToSchema(longSchema), 1000)
    rejects(decimal(2), decimal(3), ByteBuffer.wrap(Array[Byte](123)))
    rejects(Schema.create(Schema.Type.STRING), decimal(2), "1.23")
    rejects(decimal(2), Schema.create(Schema.Type.STRING), ByteBuffer.wrap(Array[Byte](123)))
    rejects(parsed(NanosOfTheDayLogicalType.addToSchema(longSchema)),
      LogicalTypes.timeMicros().addToSchema(longSchema), 1000000000L)
  }

  test("unit checks follow field aliases and values inside arrays, maps and unions") {
    def values(element: Schema) = Schema.createArray(Schema.createMap(Schema.createUnion(Schema.create(Schema.Type.NULL), element)))
    val writer = SchemaBuilder.record("Schedule").fields().name("old").`type`(values(micros)).noDefault().endRecord()
    val reader = SchemaBuilder.record("Schedule").fields().name("now").aliases("old").`type`(values(millis)).noDefault().endRecord()
    val record = new GenericData.Record(writer)
    record.put("old", java.util.List.of(java.util.Map.of("a", Long.box(1000000L))))
    rejects(writer, reader, record, Some("old"))
  }

  test("same units, an unannotated writer and skipped fields still resolve") {
    for (writer <- Seq(millis, longSchema); container <- Seq(false, true)) {
      val payload = bytes(writer, 1000L, container)
      val stream = if (container) AvroInputStream.data[Instant].from(payload).buildWithReaderSchema(millis)
        else AvroInputStream.binary[Instant].from(payload).build(writer, millis)
      Using.resource(stream)(_.iterator.toList) shouldBe List(Instant.ofEpochSecond(1))
    }
    val writer = SchemaBuilder.record("Projection").fields().requiredInt("id").name("old").`type`(micros).noDefault().endRecord()
    val reader = SchemaBuilder.record("Projection").fields().requiredInt("id").endRecord()
    val record = new GenericData.Record(writer)
    record.put("id", 7)
    record.put("old", 1000000L)
    for (container <- Seq(false, true)) {
      val payload = bytes(writer, record, container)
      val stream = if (container) AvroInputStream.data[Any](using rawDecoder).from(payload).buildWithReaderSchema(reader)
        else AvroInputStream.binary[Any](using rawDecoder).from(payload).build(writer, reader)
      Using.resource(stream)(_.iterator.next().asInstanceOf[GenericData.Record].get("id").asInstanceOf[Int]) shouldBe 7
    }
  }

  private val values = List(
    Clock(LocalDateTime.of(1969, 12, 31, 23, 59, 59, 999999999), LocalTime.of(0, 0, 0, 1)),
    Clock(LocalDateTime.of(2026, 12, 12, 9, 30, 0, 123456789), LocalTime.MAX))

  test("read LocalDateTime and LocalTime written by 5.3.0 using only the file header") {
    val file = getClass.getResourceAsStream("/logical-types/5.3.0/clock.avro")
    Using.resource(AvroInputStream.data[Clock].from(file).build)(_.iterator.toList) shouldBe values
  }

  test("data files decode LocalDateTime and LocalTime from the parsed writer schema") {
    val out = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.data[Clock].to(out).build())(stream => values.foreach(stream.write))
    Using.resource(AvroInputStream.data[Clock].from(out.toByteArray).build)(_.iterator.toList) shouldBe values
    // The supplied writer schema is ignored even through the public constructor with no reader schema.
    Using.resource(new AvroDataInputStream[Clock](new ByteArrayInputStream(out.toByteArray), Some(millis), None))(
      _.iterator.toList) shouldBe values
  }

  test("parsed legacy logical names require the correct physical type") {
    for (name <- List("timestamp-nanos", "nanos-of-the-day")) {
      val malformed = new Schema.Parser().parse(s"""{"type":"string","logicalType":"$name"}""")
      intercept[Avro4sConfigurationException](Decoder[LocalTime].decode(malformed))
      intercept[Avro4sConfigurationException](Decoder[LocalDateTime].decode(malformed))
    }
  }
}
