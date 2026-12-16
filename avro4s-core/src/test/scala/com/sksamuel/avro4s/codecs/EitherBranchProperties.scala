package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes, write}
import org.apache.avro.Schema
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll
import org.scalacheck.Arbitrary.arbitrary

import java.nio.charset.StandardCharsets
import java.time.{Instant, LocalDate, LocalTime}
import java.util.UUID

object EitherBranchProperties extends Properties("Either branch selection") {
  import EitherBranchTest.Payment

  private final class Alternative[A](val value: A)(using schemaFor: SchemaFor[A], val encoder: Encoder[A],
      val decoder: Decoder[A], val guard: TypeGuardedDecoding[A]) {
    val schema = schemaFor.schema
    val bytes = write(encoder, schema, value)
  }

  private def checkPair[A, B](a: Alternative[A], b: Alternative[B]): Boolean = {
    // Avro forbids duplicate physical types, even with different logical units.
    if (a.schema.getType == b.schema.getType) return true
    val encoder = Encoder.eitherEncoder[A, B](using a.encoder, b.encoder)
    val reader = Decoder.eitherDecoder[A, B](using a.decoder, a.guard, b.decoder, b.guard).strict
    def checkOrder(schema: Schema, index: Int): Boolean = {
      def check(value: Either[A, B], expected: Array[Byte]): Boolean =
        write(encoder, schema, value).sameElements(expected) &&
          rawBytes(encoder.directWriter(schema).write(value, _)).sameElements(expected) &&
          generic(reader, schema, expected) == value && direct(reader, schema, expected) == value
      check(Left(a.value), (index * 2).toByte +: a.bytes) &&
        check(Right(b.value), ((1 - index) * 2).toByte +: b.bytes)
    }
    checkOrder(Schema.createUnion(a.schema, b.schema), 0) && checkOrder(Schema.createUnion(b.schema, a.schema), 1)
  }

  property("scalar alternatives agree with independent wire tags in both union orders") =
    forAll { (i: Int, l: Long) =>
      import EitherMappingTest.UserId
      given SchemaFor[UserId] = SchemaFor[Long].forType[UserId]
      given Encoder[UserId] = Encoder[Long].contramap(_.value)
      given Decoder[UserId] = Decoder[Long].map(UserId.apply)
      val values: List[Alternative[?]] = List(
        new Alternative(i.toByte), new Alternative(i.toShort), new Alternative(i), new Alternative(l),
        new Alternative(i.toFloat / 16), new Alternative(l.toDouble / 16),
        new Alternative(LocalDate.ofEpochDay(i)), new Alternative(Instant.ofEpochMilli(l)),
        new Alternative(LocalTime.ofNanoOfDay(Math.floorMod(l, 86400000000000L))),
        new Alternative(UserId(l)), new Alternative(i > 0), new Alternative(new UUID(l, i.toLong)),
        new Alternative("value-" + l))
      values.forall(a => values.forall(b => checkPair(a, b)))
    }

  private def check[T: SchemaFor: Encoder: Decoder](value: T, expected: Array[Byte]): Boolean = {
    val schema = AvroSchema[T]
    val encoder = Encoder[T]
    val reader = Decoder[T].strict
    write(encoder, schema, value).sameElements(expected) &&
      rawBytes(encoder.directWriter(schema).write(value, _)).sameElements(expected) &&
      generic(reader, schema, expected) == value && direct(reader, schema, expected) == value
  }

  property("a smaller number retains the written side even when the other side can widen it") =
    forAll { (n: Int, l: Long, f: Float) =>
      check[Either[Long, Int]](Right(n), rawBytes { out => out.writeIndex(1); out.writeInt(n) }) &&
        check[Either[Long, Int]](Left(l), rawBytes { out => out.writeIndex(0); out.writeLong(l) }) &&
        check[Either[Double, Float]](Right(f), rawBytes { out => out.writeIndex(1); out.writeFloat(f) })
    }

  property("byte and short alternatives use the int tag, including beneath an option") =
    forAll { (b: Byte, s: Short) =>
      check[Either[Byte, String]](Left(b), rawBytes { out => out.writeIndex(0); out.writeInt(b) }) &&
        check[Either[String, Short]](Right(s), rawBytes { out => out.writeIndex(1); out.writeInt(s) }) &&
        check[Option[Either[Short, String]]](Some(Left(s)), rawBytes { out => out.writeIndex(1); out.writeInt(s) }) &&
        check[Option[Either[String, Byte]]](Some(Right(b)), rawBytes { out => out.writeIndex(2); out.writeInt(b) })
    }

  property("a generic boxed short or byte is exact even beside a widening long") =
    forAll { (s: Short, b: Byte) =>
      Decoder[Either[Long, Short]].decode(AvroSchema[Either[Long, Short]])(Short.box(s)) == Right(s) &&
        Decoder[Either[Long, Byte]].decode(AvroSchema[Either[Long, Byte]])(Byte.box(b)) == Right(b)
    }

  property("a date keeps its int payload when the opposite narrow type has a long schema") =
    forAll { (days: Int) =>
      given SchemaFor[Byte] = SchemaFor[Byte](Schema.create(Schema.Type.LONG))
      given SchemaFor[Short] = SchemaFor[Short](Schema.create(Schema.Type.LONG))
      val date = LocalDate.ofEpochDay(days)
      val right = rawBytes { out => out.writeIndex(1); out.writeInt(days) }
      val left = rawBytes { out => out.writeIndex(0); out.writeInt(days) }
      check[Either[Short, LocalDate]](Right(date), right) &&
        check[Either[Byte, LocalDate]](Right(date), right) &&
        check[Either[LocalDate, Short]](Left(date), left)
    }

  property("raw bytes and Avro collections keep their own alternatives") =
    forAll { (data: Array[Byte], values: List[Int]) =>
      def accepts[T: SchemaFor: Decoder]: Boolean = {
        val decode = Decoder[Either[T, Array[Byte]]].decode(AvroSchema[Either[T, Array[Byte]]])
        decode(data).exists(_.sameElements(data)) && decode(values).isLeft
      }
      accepts[List[Int]] && accepts[Seq[Int]] && accepts[Vector[Int]]
    }

  property("strings stored as bytes or fixed stay distinct from a UUID encoded as text") =
    forAll(Gen.uuid, Gen.alphaNumStr) { (id, suffix) =>
      val text = "東京" + suffix
      val bytes = text.getBytes(StandardCharsets.UTF_8)
      def verify(binary: Schema, expected: Array[Byte]): Boolean = {
        given SchemaFor[String] = SchemaFor[String](binary)
        check[Either[String, UUID]](Right(id), rawBytes { out => out.writeIndex(1); out.writeString(id.toString) }) &&
          check[Either[String, UUID]](Left(text), expected)
      }
      verify(Schema.create(Schema.Type.BYTES), rawBytes { out => out.writeIndex(0); out.writeBytes(bytes) }) &&
        verify(Schema.createFixed("Text", null, "example", bytes.length),
          rawBytes { out => out.writeIndex(0); out.writeFixed(bytes) })
    }

  property("physical representations of logical alternatives and byte lists keep their payloads") =
    forAll(Gen.choose(-99999999, 99999999), arbitrary[Int], arbitrary[Long], Gen.listOf(arbitrary[Byte])) {
      (cents, days, millis, bytes) =>
        val row = Payment(Left(BigDecimal(cents, 2)), Right(LocalDate.ofEpochDay(days)), Right(bytes), Left(Instant.ofEpochMilli(millis)))
        val expected = rawBytes { out =>
          out.writeIndex(0); out.writeBytes(BigInt(cents).toByteArray)
          out.writeIndex(1); out.writeInt(days)
          out.writeIndex(1); out.writeBytes(bytes.toArray)
          out.writeIndex(0); out.writeLong(millis)
        }
        check(row, expected)
    }
}
