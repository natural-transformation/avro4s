package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes, write}
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.time.{Instant, LocalDate}
import scala.util.Using

object EitherBranchTest {
  case class Payment(price: Either[BigDecimal, String] = Left(BigDecimal("0.00")),
                     day: Either[String, LocalDate] = Right(LocalDate.ofEpochDay(1)),
                     bytes: Either[String, List[Byte]] = Left("empty"),
                     time: Either[Instant, Boolean] = Right(false))
  case class Amount(n: Either[Long, Int] = Left(0L))
}

class EitherBranchTest extends AnyFunSuite with Matchers {
  import EitherBranchTest.*

  test("an explicit int or float branch wins over a numeric promotion") {
    val schema = AvroSchema[Amount]
    val bytes = Array[Byte](2, 14)
    for (decoder <- List(Decoder[Amount], Decoder[Amount].strict)) {
      generic(decoder, schema, bytes) shouldBe Amount(Right(7))
      direct(decoder, schema, bytes) shouldBe Amount(Right(7))
    }
    val floats = AvroSchema[Either[Double, Float]]
    val raw = rawBytes { out => out.writeIndex(1); out.writeFloat(1.5f) }
    direct(Decoder[Either[Double, Float]], floats, raw) shouldBe Right(1.5f)
  }

  test("present logical values and byte lists do not turn into field defaults") {
    val schema = new Schema.Parser().parse(AvroSchema[Payment].toString)
    val payment = Payment(Left(BigDecimal("12.34")), Right(LocalDate.ofEpochDay(2)),
      Right(List[Byte](1, 2, 3)), Left(Instant.ofEpochMilli(99)))
    val bytes = write(Encoder[Payment], schema, payment)
    for (decoder <- List(Decoder[Payment], Decoder[Payment].strict)) {
      generic(decoder, schema, bytes) shouldBe payment
      direct(decoder, schema, bytes) shouldBe payment
    }
  }

  test("optional narrow Either alternatives work in binary, JSON and data files") {
    type Choice = Option[Either[Short, String]]
    val values: List[Choice] = List(None, Some(Left(Short.MinValue)), Some(Right("ok")), Some(Left(Short.MaxValue)))
    val schema = AvroSchema[Choice]
    for (format <- List(AvroFormat.Binary, AvroFormat.Data, AvroFormat.Json)) {
      val bytes = new ByteArrayOutputStream()
      val out = format match {
        case AvroFormat.Binary => AvroOutputStream.binary[Choice]
        case AvroFormat.Json => AvroOutputStream.json[Choice]
        case AvroFormat.Data => AvroOutputStream.data[Choice]
      }
      Using.resource(out.to(bytes).build())(_.write(values))
      val in = format match {
        case AvroFormat.Binary => AvroInputStream.binary[Choice]
        case AvroFormat.Json => AvroInputStream.json[Choice]
        case AvroFormat.Data => AvroInputStream.data[Choice]
      }
      Using.resource(in.from(bytes.toByteArray).build(schema, schema))(_.iterator.toList) shouldBe values
    }
  }

  test("an explicit custom guard still controls dispatch") {
    given TypeGuardedDecoding[Long] = new TypeGuardedDecoding[Long] {
      def guard(schema: Schema): PartialFunction[Any, Boolean] = { case _: Int => true }
    }
    val schema = AvroSchema[Either[Long, Int]]
    Decoder[Either[Long, Int]].decode(schema)(7) shouldBe Left(7L)
  }

  test("a UUID reader accepts UTF-8 bytes and fixed text without claiming the string alternative") {
    val id = java.util.UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
    val bytes = id.toString.getBytes(java.nio.charset.StandardCharsets.UTF_8)
    val reader = Decoder[Either[java.util.UUID, String]]
    for (binary <- List(Schema.create(Schema.Type.BYTES), Schema.createFixed("Id", null, "example", 36))) {
      val schema = Schema.createUnion(binary, AvroSchema[String])
      val first = rawBytes { out =>
        out.writeIndex(0)
        if (binary.getType == Schema.Type.BYTES) out.writeBytes(bytes) else out.writeFixed(bytes)
      }
      val second = rawBytes { out => out.writeIndex(1); out.writeString(id.toString) }
      generic(reader, schema, second) shouldBe Right(id.toString)
      direct(reader, schema, second) shouldBe Right(id.toString)
      generic(reader, schema, first) shouldBe Left(id)
      direct(reader, schema, first) shouldBe Left(id)
    }
  }

  test("a bytes alternative cannot steal a named fixed decimal") {
    val decimal = org.apache.avro.LogicalTypes.decimal(8, 2).addToSchema(Schema.createFixed("Amount", null, "example", 4))
    val schema = Schema.createUnion(Schema.create(Schema.Type.BYTES), decimal)
    type Choice = Either[List[Byte], BigDecimal]
    val expected: Choice = Right(BigDecimal("12.34"))
    val bytes = write(Encoder[Choice], schema, expected)
    val reader = Decoder[Choice]
    generic(reader, schema, bytes) shouldBe expected
    direct(reader, schema, bytes) shouldBe expected
  }

  test("a custom narrow encoder is not replaced by the built-in int adapter") {
    given Encoder[Short] = Encoder[Short](s => Int.box(s.toInt + 100))
    type Choice = Either[String, Short]
    val schema = AvroSchema[Choice]
    val encoder = Encoder[Choice]
    val expected = rawBytes { out => out.writeIndex(1); out.writeInt(103) }
    val choice: Choice = Right(3)
    write(encoder, schema, choice) shouldBe expected
    rawBytes(encoder.directWriter(schema).write(choice, _)) shouldBe expected
  }

  test("boxed byte and short values match their own side before widening to long") {
    val shorts = Decoder[Either[Long, Short]].decode(AvroSchema[Either[Long, Short]])
    val bytes = Decoder[Either[Long, Byte]].decode(AvroSchema[Either[Long, Byte]])
    shorts(Short.box(5)) shouldBe Right(5.toShort)
    bytes(Byte.box(5)) shouldBe Right(5.toByte)
    Decoder[Either[Long, String]].decode(AvroSchema[Either[Long, String]])(Byte.box(5)) shouldBe Left(5L)
  }

  test("a short declared as long cannot write into the date branch") {
    given SchemaFor[Short] = SchemaFor[Short](Schema.create(Schema.Type.LONG))
    type Choice = Either[Short, LocalDate]
    val schema = AvroSchema[Choice]
    val value: Choice = Left(5)
    val encoder = Encoder[Choice]
    intercept[org.apache.avro.AvroRuntimeException](write(encoder, schema, value))
    intercept[org.apache.avro.AvroRuntimeException](rawBytes(encoder.directWriter(schema).write(value, _)))
  }

  test("a custom long writer for a short leaves the logical int alternative intact") {
    given SchemaFor[Short] = SchemaFor[Short](Schema.create(Schema.Type.LONG))
    given Encoder[Short] = Encoder[Short](s => Long.box(s.toLong))
    type Choice = Either[Short, LocalDate]
    val schema = AvroSchema[Choice]
    val encoder = Encoder[Choice]
    val reader = Decoder[Choice]
    val left = rawBytes { out => out.writeIndex(0); out.writeLong(5) }
    val right = rawBytes { out => out.writeIndex(1); out.writeInt(10) }
    val day: Choice = Right(LocalDate.ofEpochDay(10))
    write(encoder, schema, Left(5)) shouldBe left
    rawBytes(encoder.directWriter(schema).write(Left(5), _)) shouldBe left
    write(encoder, schema, day) shouldBe right
    rawBytes(encoder.directWriter(schema).write(day, _)) shouldBe right
    generic(reader, schema, right) shouldBe day
    direct(reader, schema, right) shouldBe day
  }

  test("a raw byte array prefers bytes but still supplies an unambiguous collection") {
    val data = Array[Byte](1, 2, 3)
    def decode[T: SchemaFor: Decoder] = Decoder[T].decode(AvroSchema[T])(data)
    decode[Either[List[Int], Array[Byte]]] shouldBe Right(data)
    decode[Either[Vector[Int], Array[Byte]]] shouldBe Right(data)
    decode[Either[Seq[Int], Array[Byte]]] shouldBe Right(data)
    decode[Either[Array[Byte], List[Int]]] shouldBe Left(data)
    decode[Either[List[Int], String]] shouldBe Left(List(1, 2, 3))
  }

  test("a time-millis value keeps its branch beside a byte mapped to long") {
    val millis = org.apache.avro.LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT))
    val schema = Schema.createUnion(Schema.create(Schema.Type.LONG), millis)
    type Choice = Either[Byte, java.time.LocalTime]
    val reader = Decoder[Choice]
    val expected = Right(java.time.LocalTime.ofNanoOfDay(10000000L))
    val bytes = rawBytes { out => out.writeIndex(1); out.writeInt(10) }
    generic(reader, schema, bytes) shouldBe expected
    direct(reader, schema, bytes) shouldBe expected
  }

  test("reversed plain numeric alternatives still work after Java serialization") {
    type Choice = Either[Long, Byte]
    val schema = Schema.createUnion(Schema.create(Schema.Type.INT), Schema.create(Schema.Type.LONG))
    val encoder = UnionCodecSafetyTest.roundTrip(Encoder[Choice])
    val reader = UnionCodecSafetyTest.roundTrip(Decoder[Choice])
    val bytes = rawBytes { out => out.writeIndex(0); out.writeInt(-5) }
    val expected: Choice = Right(-5)
    generic(reader, schema, bytes) shouldBe expected
    direct(reader, schema, bytes) shouldBe expected
    write(encoder, schema, expected) shouldBe bytes
    rawBytes(encoder.directWriter(schema).write(expected, _)) shouldBe bytes
  }

  test("a reversed numeric schema still selects a narrow value by int name") {
    type Choice = Either[Short, Long]
    val schema = Schema.createUnion(Schema.create(Schema.Type.LONG), Schema.create(Schema.Type.INT))
    val encoder = Encoder[Choice]
    val reader = Decoder[Choice]
    for (choice <- List[Choice](Left(-7), Right(1L << 42))) {
      val bytes = write(encoder, schema, choice)
      bytes.head shouldBe (if (choice.isLeft) 2.toByte else 0.toByte)
      rawBytes(encoder.directWriter(schema).write(choice, _)) shouldBe bytes
      direct(reader, schema, bytes) shouldBe choice
    }
  }
}
