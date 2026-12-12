package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.streams.input.LogicalUnitsInputTest.Clock
import org.apache.avro.{LogicalTypes, Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.apache.avro.io.EncoderFactory
import org.scalacheck.{Arbitrary, Gen, Properties}
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.{DateTimeException, Instant, LocalDateTime, LocalTime, ZoneOffset}
import scala.util.{Failure, Success, Try, Using}

object LogicalUnitProperties extends Properties("Logical units") {
  import DirectDecodeSupport.*

  private val timestamps = List(
    LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG)) -> 1000000L,
    LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG)) -> 1000L,
    new Schema.Parser().parse("""{"type":"long","logicalType":"timestamp-nanos"}""") -> 1L
  )

  // Start with the mathematical count, including values just outside either endpoint.
  private val counts = Gen.frequency(
    2 -> Arbitrary.arbitrary[Long].map(BigInt(_)),
    3 -> (for {
      limit <- Gen.oneOf(Long.MinValue, Long.MaxValue)
      delta <- Gen.choose(-1000, 1000)
    } yield BigInt(limit) + delta)
  )

  private def checkEpoch[T: Encoder: Decoder](schema: Schema, raw: BigInt, value: T, rounded: T): Boolean = {
    def encoded = Encoder[T].encode(schema)(value)
    def bytes = rawBytes(Encoder[T].directWriter(schema).write(value, _))
    if (raw.isValidLong) {
      val expected = rawBytes(_.writeLong(raw.longValue))
      encoded == Long.box(raw.longValue) && bytes.sameElements(expected) &&
        Decoder[T].decode(schema)(raw.longValue) == rounded && direct(Decoder[T], schema, expected) == rounded
    } else {
      Try(encoded).failed.toOption.exists(_.isInstanceOf[ArithmeticException]) &&
        Try(bytes).failed.toOption.exists(_.isInstanceOf[ArithmeticException])
    }
  }

  property("timestamps discard sub-unit fractions, retaining exactly the counts that fit a Long") =
    forAll(counts, Gen.choose(0L, 999999L)) { (count, remainder) =>
      timestamps.forall { (schema, nanos) =>
        val total = count * nanos
        val rounded = Instant.ofEpochSecond((total / 1000000000).longValue, (total % 1000000000).longValue)
        val value = rounded.plusNanos(remainder % nanos)
        def local(t: Instant) = LocalDateTime.ofInstant(t, ZoneOffset.UTC)
        checkEpoch(schema, count, value, rounded) && checkEpoch(schema, count, local(value), local(rounded))
      }
    }

  private val dayMicros = 86400000000L
  private val micros = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG))
  private val times = Gen.oneOf(
    Gen.choose(0L, dayMicros - 1), Gen.choose(-1000L, -1L),
    Gen.choose(dayMicros, dayMicros + 1000), Arbitrary.arbitrary[Long])

  property("time of day rejects arithmetic overflow and values outside the day separately") =
    forAll(times) { n =>
      val nanos = BigInt(n) * 1000
      def correct(result: Try[LocalTime]): Boolean = result match {
        case Success(t) => nanos == BigInt(t.toNanoOfDay)
        case Failure(_: ArithmeticException) => !nanos.isValidLong
        case Failure(_: DateTimeException) => nanos.isValidLong && (n < 0 || n >= dayMicros)
        case _ => false
      }
      correct(Try(Decoder[LocalTime].decode(micros)(n))) &&
        correct(Try(direct(Decoder[LocalTime], micros, rawBytes(_.writeLong(n)))))
    }

  private val clockEncoder = Encoder[Clock]
  private val clockDecoder = Decoder[Clock]
  private val clockSchema = AvroSchema[Clock]

  property("file headers preserve nanoseconds across the epoch and throughout the day") =
    forAll(Arbitrary.arbitrary[Long], Gen.choose(0L, dayMicros * 1000 - 1)) { (offset, time) =>
      val instant = Instant.EPOCH.plusNanos(offset)
      val clock = Clock(LocalDateTime.ofInstant(instant, ZoneOffset.UTC), LocalTime.ofNanoOfDay(time))
      val out = new ByteArrayOutputStream()
      Using.resource(AvroOutputStream.data(clockSchema, clockEncoder).to(out).build())(_.write(clock))
      Using.resource(AvroInputStream.data[Clock](using clockDecoder).from(out.toByteArray).build) { in =>
        in.iterator.toList == List(clock)
      }
    }

  private def nested(field: Schema): Schema =
    Schema.createArray(Schema.createMap(Schema.createUnion(Schema.create(Schema.Type.NULL), field)))

  private val idDecoder = new Decoder[Int] {
    def decode(schema: Schema): Any => Int = row => row.asInstanceOf[GenericData.Record].get("id").asInstanceOf[Int]
  }

  property("unannotated messages still resolve aliases, numeric promotion and reader defaults") =
    forAll { (id: Int, active: Boolean) =>
      val writer = SchemaBuilder.record("Account").fields().requiredInt("oldId").endRecord()
      val reader = SchemaBuilder.record("Account").fields()
        .name("id").aliases("oldId").`type`().longType().noDefault()
        .name("active").`type`().booleanType().booleanDefault(active).endRecord()
      val bytes = binaryOf(writer, recordOf(writer, "oldId" -> id))
      val decoder = new Decoder[GenericData.Record] {
        def decode(schema: Schema): Any => GenericData.Record = _.asInstanceOf[GenericData.Record]
      }
      Using.resource(AvroInputStream.binary[GenericData.Record](using decoder).from(bytes).build(writer, reader)) { in =>
        val rows = in.iterator.toList
        rows.size == 1 && rows.head.get("id").equals(Long.box(id.toLong)) && rows.head.get("active") == active
      }
    }

  private def checkResolution(actual: Schema, requested: Schema, value: AnyRef, id: Int, reject: Boolean): Boolean = {
    val oldName = "old_" + Integer.toUnsignedString(id)
    val writer = SchemaBuilder.record("History").fields().requiredInt("id")
      .name(oldName).`type`(nested(actual)).noDefault().endRecord()
    val reader = SchemaBuilder.record("History").fields().requiredInt("id")
      .name("now").aliases(oldName).`type`(nested(requested)).noDefault().endRecord()
    val projection = SchemaBuilder.record("History").fields().requiredInt("id").endRecord()
    val row = recordOf(writer, "id" -> id, oldName -> java.util.List.of(java.util.Map.of("a", value)))
    val datum = new GenericDatumWriter[GenericData.Record](writer)
    val file = new ByteArrayOutputStream()
    Using.resource(new DataFileWriter(datum).create(writer, file))(_.append(row))
    val json = new ByteArrayOutputStream()
    val out = EncoderFactory.get().jsonEncoder(writer, json)
    datum.write(row, out)
    out.flush()

    def check(input: => AvroInputStream[Int], fail: Boolean): Boolean = Try(input) match {
      case Failure(e: Avro4sConfigurationException) => fail && e.getMessage.contains(s"writer field '$oldName'")
      case Success(stream) => Using.resource(stream)(in => !fail && in.iterator.toList == List(id))
      case _ => false
    }
    val binary = binaryOf(writer, row)
    check(AvroInputStream.binary[Int](using idDecoder).from(binary).build(writer, reader), reject) &&
      check(AvroInputStream.json[Int](using idDecoder).from(json.toByteArray).build(writer, reader), reject) &&
      // The file's actual header wins even if a caller supplies the requested schema for both.
      check(AvroInputStream.data[Int](using idDecoder).from(file.toByteArray).build(reader, reader), reject) &&
      check(AvroInputStream.binary[Int](using idDecoder).from(binary).build(writer, projection), false)
  }

  property("aliased nested timestamps only reject differing known units") =
    forAll(Gen.oneOf(timestamps), Gen.oneOf(timestamps), Arbitrary.arbitrary[Long], Arbitrary.arbitrary[Boolean]) {
      (from, to, n, annotated) =>
        val actual = if (annotated) from._1 else Schema.create(Schema.Type.LONG)
        checkResolution(actual, to._1, Long.box(n), n.toInt, annotated && from._2 != to._2)
    }

  private def decimal(scale: Int) = LogicalTypes.decimal(10, scale).addToSchema(Schema.create(Schema.Type.BYTES))

  property("decimal text and bytes cannot be interchanged and decimal scales must match") =
    forAll(Gen.choose(0, 10), Gen.choose(0, 10), Arbitrary.arbitrary[Int], Gen.choose(0, 3)) {
      (from, to, n, mode) =>
        val text = Schema.create(Schema.Type.STRING)
        val value = ByteBuffer.wrap(BigInt(n).toByteArray)
        mode match {
          case 0 => checkResolution(text, decimal(to), n.toString, n, true)
          case 1 => checkResolution(decimal(from), text, value, n, true)
          case 2 => checkResolution(decimal(from), decimal(from), value, n, false)
          case _ => checkResolution(decimal(from), decimal(to), value, n, from != to)
        }
    }
}
