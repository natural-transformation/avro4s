package com.sksamuel.avro4s.record.decoder

import com.sksamuel.avro4s.*
import org.apache.avro.generic.GenericData
import org.apache.avro.{Conversions, LogicalTypes, Schema}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.nio.ByteBuffer
import java.time.{Instant, LocalTime}

object UnionFieldEvolutionTest {
  type Amount = Either[String, BigDecimal]
  case class Payment(value: Amount)
  case class Payments(value: Map[String, List[Option[Amount]]])
  case class Balance(value: Either[Boolean, BigDecimal])
  case class Label(value: Either[String, Int])
  case class Price(value: BigDecimal = BigDecimal("1.00"))
  case class Time(value: Either[String, Instant])
  case class Clock(value: Either[String, LocalTime])
  case class Envelope(value: Time = Time(Left("default")))
  case class Reading(value: Double = -1.0)
  case class Result(value: Either[String, Double] = Left("default"))
}

class UnionFieldEvolutionTest extends AnyFunSuite with Matchers {
  import UnionFieldEvolutionTest.*

  private val text = Schema.create(Schema.Type.STRING)
  private val decimal = LogicalTypes.decimal(8, 4).addToSchema(Schema.create(Schema.Type.BYTES))
  private val amount = new Conversions.DecimalConversion().toBytes(new java.math.BigDecimal("12.5000"),
    decimal, decimal.getLogicalType)

  private def record(field: Schema, value: Any): GenericData.Record = {
    val schema = Schema.createRecord("Written", null, null, false, java.util.List.of(new Schema.Field("value", field)))
    val row = new GenericData.Record(schema)
    row.put(0, value)
    row
  }

  test("a changed scale never reassigns the decimal or its text alternative, including under strict decoding") {
    val prepared = AvroSchema[Payment]
    val reversed = Schema.createUnion(decimal, text)
    for (decoder <- List(Decoder[Payment], Decoder[Payment].strict)) {
      val read = decoder.decode(prepared)
      for (schema <- List(Schema.createUnion(text, decimal), reversed, decimal)) {
        read(record(schema, amount)) shouldBe Payment(Right(BigDecimal("12.5000")))
      }
      // The unscaled decimal 65 is also the UTF-8 byte for A. Both wrong
      // branch choices would yield plausible values without a conversion error.
      read(record(reversed, ByteBuffer.wrap(Array[Byte](65)))) shouldBe Payment(Right(BigDecimal("0.0065")))
      read(record(reversed, new Utf8("42"))) shouldBe Payment(Left("42"))
      read(record(prepared.getField("value").schema(), amount)) shouldBe Payment(Right(BigDecimal("1250.00")))
    }
  }

  test("map values and nullable array elements retain their declared order and writer scale") {
    val choice = Schema.createUnion(decimal, Schema.create(Schema.Type.NULL), text)
    val raw = java.util.Arrays.asList[AnyRef](null, amount, new Utf8("paid"))
    val row = record(Schema.createMap(Schema.createArray(choice)), java.util.Map.of("a", raw))
    Decoder[Payments].strict.decode(AvroSchema[Payments])(row) shouldBe
      Payments(Map("a" -> List(None, Some(Right(BigDecimal("12.5000"))), Some(Left("paid")))))
  }

  test("a single unmatched decimal can change storage, but two candidates cannot be guessed") {
    val flag = Schema.create(Schema.Type.BOOLEAN)
    val read = Decoder[Balance].strict.decode(AvroSchema[Balance])
    read(record(Schema.createUnion(text, flag), new Utf8("12.34"))) shouldBe Balance(Right(BigDecimal("12.34")))
    val fixed = LogicalTypes.decimal(8, 3).addToSchema(Schema.createFixed("Other", null, "test", 4))
    val ambiguous = Schema.createUnion(flag, text, fixed)
    intercept[Avro4sConfigurationException](read(record(ambiguous, new Utf8("12.34"))))
  }

  test("a decimal cannot supply a missing String branch just because its bytes are valid UTF-8") {
    val read = Decoder[Label].strict.decode(AvroSchema[Label])
    val written = Schema.createUnion(decimal, AvroSchema[Int])
    intercept[Avro4sDecodingException](read(record(written, ByteBuffer.wrap(Array[Byte](65)))))
  }

  test("timestamp and time branches use the written unit even when the physical type changes") {
    val micros = LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val millis = LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT))
    Decoder[Time].decode(AvroSchema[Time])(record(Schema.createUnion(micros, text), 1000001L)) shouldBe
      Time(Right(Instant.ofEpochSecond(1, 1000)))
    Decoder[Clock].decode(AvroSchema[Clock])(record(Schema.createUnion(millis, text), 42)) shouldBe
      Clock(Right(LocalTime.ofNanoOfDay(42000000L)))
  }

  test("present numbers widen before a record can substitute a Scala default") {
    val float = Schema.create(Schema.Type.FLOAT)
    val nullable = Schema.createUnion(Schema.create(Schema.Type.NULL), float)
    val read = Decoder[Reading].decode(AvroSchema[Reading])
    read(record(float, 1.5f)) shouldBe Reading(1.5)
    read(record(nullable, 1.5f)) shouldBe Reading(1.5)
    Decoder[Reading].decode(record(nullable, null).getSchema)(record(nullable, 1.5f)) shouldBe Reading(1.5)
    val choice = Schema.createUnion(Schema.create(Schema.Type.INT), text)
    val readResult = Decoder[Result].decode(AvroSchema[Result])
    readResult(record(choice, 7)) shouldBe Result(Right(7.0))
    readResult(record(choice, new Utf8("ok"))) shouldBe Result(Left("ok"))
  }

  test("a failed decoder preparation for a different storage type reaches the selected policy") {
    val decoder = Decoder[Price]
    val row = record(Schema.create(Schema.Type.LONG), 7L)
    val reader = AvroSchema[Price]
    decoder.decode(reader)(row) shouldBe Price()
    val checked = decoder.withPolicy(DecodingPolicy.RejectConfigurationErrors)
    intercept[Avro4sConfigurationException](checked.decode(reader)(row))
  }

  test("a compatible custom decoder can still widen using its own prepared schema") {
    given Decoder[Double] = new Decoder[Double] {
      def decode(schema: Schema): Any => Double = {
        require(schema.getType == Schema.Type.DOUBLE)
        _.asInstanceOf[java.lang.Number].doubleValue()
      }
    }
    val read = Decoder[Reading].decode(AvroSchema[Reading])
    read(record(AvroSchema[Int], 9)) shouldBe Reading(9.0)
  }

  test("configuration checks prevent an incompatible nested time schema from defaulting the entire record") {
    val wrong = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val inner = record(Schema.createUnion(text, wrong), 1000000L)
    val outer = record(inner.getSchema, inner)
    val prepared = record(AvroSchema[Time], null).getSchema
    val decoder = Decoder[Envelope]
    decoder.decode(prepared)(outer) shouldBe Envelope()
    val checked = decoder.withPolicy(DecodingPolicy.RejectConfigurationErrors)
    intercept[Avro4sConfigurationException](checked.decode(prepared)(outer))
  }
}
