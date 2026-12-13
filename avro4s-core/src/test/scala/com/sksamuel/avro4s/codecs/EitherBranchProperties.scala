package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes, write}
import org.apache.avro.Schema
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll
import org.scalacheck.Arbitrary.arbitrary

import java.nio.charset.StandardCharsets
import java.time.{Instant, LocalDate}
import java.util.UUID

object EitherBranchProperties extends Properties("Either branch selection") {
  import EitherBranchTest.Payment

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
