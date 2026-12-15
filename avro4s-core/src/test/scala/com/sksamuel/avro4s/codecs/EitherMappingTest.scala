package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes, write}
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object EitherMappingTest {
  @AvroNamespace("accept") @AvroName("Result") case class Accepted(id: Int)
  @AvroNamespace("reject") @AvroName("Result") case class Rejected(id: Int)
  type Result = Either[Rejected, Accepted]
  case class Reply(result: Result)
  enum Good { case Paid, Free }
  enum Bad { case Expired, Cancelled }
  case class Age(years: Short) extends AnyVal
  case class Note(note: Option[Int])
}

class EitherMappingTest extends AnyFunSuite with Matchers {
  import EitherMappingTest.*

  private val reversed = Schema.createUnion(AvroSchema[Accepted], AvroSchema[Rejected])

  private def check[T](encoder: Encoder[T], decoder: Decoder[T], schema: Schema, value: T, bytes: Array[Byte]): Unit = {
    write(encoder, schema, value) shouldBe bytes
    rawBytes(encoder.directWriter(schema).write(value, _)) shouldBe bytes
    generic(decoder, schema, bytes) shouldBe value
    direct(decoder, schema, bytes) shouldBe value
  }

  test("by-name binding matches full names and retains the actual wire indices inside a record") {
    given Codec[Result] = EitherCodec.byName
    val schema = SchemaBuilder.record("Reply").fields().name("result").`type`(reversed).noDefault().endRecord()
    check(Encoder[Reply], Decoder[Reply].strict, schema, Reply(Right(Accepted(7))), Array[Byte](0, 14))
    check(Encoder[Reply], Decoder[Reply], schema, Reply(Left(Rejected(8))), Array[Byte](2, 16))
  }

  test("old positional writes keep their meaning under the default codec") {
    val value: Result = Right(Accepted(7))
    val bytes = Array[Byte](2, 14)
    check(Encoder[Result], Decoder[Result], reversed, value, bytes)
    generic(EitherCodec.byName[Rejected, Accepted], reversed, bytes) shouldBe Left(Rejected(7))
  }

  test("by-name enum binding uses the enum name independently of symbol mapping") {
    val codec = EitherCodec.byName[Bad, Good]
    val schema = Schema.createUnion(AvroSchema[Good], AvroSchema[Bad])
    check(codec, codec, schema, Right(Good.Paid), Array[Byte](0, 0))
    check(codec, codec, schema, Left(Bad.Expired), Array[Byte](2, 0))
  }

  test("a missing or ambiguous name cannot silently fall back to position") {
    val codec = EitherCodec.byName[Rejected, Accepted]
    val unrelated = Schema.createUnion(AvroSchema[Rejected], AvroSchema[Note])
    intercept[Avro4sConfigurationException](codec.encode(unrelated))
    intercept[Avro4sConfigurationException](codec.directReader(unrelated))
    intercept[Avro4sConfigurationException](EitherCodec.byName[Accepted, Accepted])
  }

  test("Avro identifies a CharSequence beyond the legacy String and Utf8 guard") {
    val schema = AvroSchema[Either[Int, String]]
    Decoder[Either[Int, String]].decode(schema)(new java.lang.StringBuilder("ok")) shouldBe Right("ok")
  }

  test("a numeric branch widens only values of its declared writer type") {
    val reader = Decoder[Either[String, Double]]
    val schema = Schema.createUnion(AvroSchema[String], AvroSchema[Int])
    val bytes = Array[Byte](2, 14)
    generic(reader, schema, bytes) shouldBe Right(7.0)
    direct(reader, schema, bytes) shouldBe Right(7.0)
    intercept[Avro4sDecodingException](reader.decode(schema)(7L))
    val floats = Decoder[Either[String, Float]]
    generic(floats, schema, bytes) shouldBe Right(7.0f)
    direct(floats, schema, bytes) shouldBe Right(7.0f)
  }

  test("a declared promotion cannot take an exact numeric match away from its peer") {
    val reader = Decoder[Either[Double, Long]]
    val schema = Schema.createUnion(AvroSchema[Long], AvroSchema[Double])
    val bytes = Array[Byte](0, 14)
    generic(reader, schema, bytes) shouldBe Right(7L)
    direct(reader, schema, bytes) shouldBe Right(7L)
  }

  test("a custom guard keeps precedence even when Avro has an explicit index") {
    given TypeGuardedDecoding[Long] = new TypeGuardedDecoding[Long] {
      def guard(schema: Schema): PartialFunction[Any, Boolean] = { case _: Int => true }
    }
    type Number = Either[Long, Int]
    val bytes = Array[Byte](2, 14)
    generic(Decoder[Number], AvroSchema[Number], bytes) shouldBe Left(7L)
    direct(Decoder[Number], AvroSchema[Number], bytes) shouldBe Left(7L)
  }

  test("contramap preserves narrow values inside Option and Either without changing scalar boxes") {
    given SchemaFor[Age] = SchemaFor[Short].forType[Age]
    given Encoder[Age] = Encoder[Short].contramap[Age](_.years)
    given Decoder[Age] = Decoder[Short].map(Age.apply)
    type Choice = Either[String, Age]
    val age = Age(7)
    Encoder[Age].encode(AvroSchema[Age])(age).getClass shouldBe classOf[java.lang.Short]
    check(Encoder[Option[Age]], Decoder[Option[Age]], AvroSchema[Option[Age]], Some(age), Array[Byte](2, 14))
    check(Encoder[Choice], Decoder[Choice], AvroSchema[Choice], Right(age), Array[Byte](2, 14))
  }

  test("narrow scalar Integer representation is opt-in") {
    Encoder.shortAsInt.encode(AvroSchema[Short])(Short.MinValue).getClass shouldBe classOf[java.lang.Integer]
    Encoder.byteAsInt.encode(AvroSchema[Byte])(Byte.MaxValue).getClass shouldBe classOf[java.lang.Integer]
    check(Encoder.shortAsInt, Decoder[Short], AvroSchema[Short], 7.toShort, Array[Byte](14))
    check(Encoder.byteAsInt, Decoder[Byte], AvroSchema[Byte], (-7).toByte, Array[Byte](13))
  }

  test("the opt-in int box cannot steal a neighboring date branch from a custom long schema") {
    given Encoder[Short] = Encoder.shortAsInt
    type Choice = Either[Short, java.time.LocalDate]
    val schema = Schema.createUnion(AvroSchema[Long], AvroSchema[java.time.LocalDate])
    val encoder = Encoder[Choice]
    val value: Choice = Left(7.toShort)
    intercept[org.apache.avro.AvroRuntimeException](write(encoder, schema, value))
    intercept[org.apache.avro.AvroRuntimeException](rawBytes(encoder.directWriter(schema).write(value, _)))
  }

  test("narrow adaptation retains a decorator's transformation on both writer paths") {
    given Encoder[Byte] = new Encoder.Delegating(Encoder.ByteEncoder) {
      override def encode(schema: Schema): Byte => AnyRef = {
        val encodeByte = super.encode(schema)
        value => encodeByte((value + 1).toByte)
      }
    }
    val encoder = Encoder[Option[Byte]]
    val schema = AvroSchema[Option[Byte]]
    write(encoder, schema, Some(6.toByte)) shouldBe Array[Byte](2, 14)
    rawBytes(encoder.directWriter(schema).write(Some(6.toByte), _)) shouldBe Array[Byte](2, 14)
  }

  test("transparent delegates retain flattened record unions and absent optional values") {
    import EitherRecordUnionTest.{Circle, Shape}
    given Encoder[Shape] = new Encoder.Delegating(Encoder.derived[Shape])
    given Decoder[Shape] = new Decoder.Delegating(Decoder.derived[Shape])
    given Decoder[Option[Int]] = new Decoder.Delegating(new decoders.OptionDecoder(Decoder[Int]))
    type Choice = Either[String, Shape]
    val schema = AvroSchema[Choice]
    val index = schema.getIndexNamed(AvroSchema[Circle].getFullName)
    check(Encoder[Choice], Decoder[Choice], schema, Right(Circle(7)), Array[Byte]((index * 2).toByte, 14))
    val empty = SchemaBuilder.record("Note").fields().endRecord()
    Decoder[Note].decode(empty)(new GenericData.Record(empty)) shouldBe Note(None)
  }
}
