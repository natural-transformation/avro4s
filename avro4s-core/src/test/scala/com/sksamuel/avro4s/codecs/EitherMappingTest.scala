package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes, write}
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import java.io.ByteArrayOutputStream
import java.time.{Instant, LocalDate, LocalTime}
import scala.util.Using

object EitherMappingTest {
  @AvroNamespace("accept") @AvroName("Result") case class Accepted(id: Int)
  @AvroNamespace("reject") @AvroName("Result") case class Rejected(id: Int)
  type Result = Either[Rejected, Accepted]
  case class Reply(result: Result)
  enum Good { case Paid, Free }
  enum Bad { case Expired, Cancelled }
  case class Age(years: Short) extends AnyVal
  case class Note(note: Option[Int])
  case class UserId(value: Long)
  case class ManualId(value: Long)
  case class Quantity(value: Int)
  case class Reading(id: Int, amount: Either[Long, Quantity])
  case class Times(values: List[Option[Either[String, LocalTime]]])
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

  test("a supplied date and double union retains the written side when only the header is read") {
    type Choice = Either[Double, LocalDate]
    val schema = Schema.createUnion(AvroSchema[LocalDate], AvroSchema[Double])
    val values: List[Choice] = List(Left(2.5), Right(LocalDate.ofEpochDay(20800)))
    val file = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.data(schema, Encoder[Choice]).to(file).build())(_.write(values))
    for (decoder <- List(Decoder[Choice], Decoder[Choice].strict)) {
      val stream = AvroInputStream.data[Choice](using decoder).from(file.toByteArray).build
      Using.resource(stream)(_.iterator.toList) shouldBe values
    }
  }

  test("a mapped long and a double find their own branches in a reversed union") {
    given Encoder[UserId] = Encoder[Long].contramap(_.value)
    given Decoder[UserId] = Decoder[Long].map(UserId.apply).strict
    type Choice = Either[Double, UserId]
    val schema = Schema.createUnion(AvroSchema[Long], AvroSchema[Double])
    check(Encoder[Choice], Decoder[Choice], schema, Right(UserId(7)), Array[Byte](0, 14))
    val amount = rawBytes { out => out.writeIndex(1); out.writeDouble(2.5) }
    check(Encoder[Choice], Decoder[Choice], schema, Left(2.5), amount)
  }

  test("a reversed int widens to a mapped Long while a double keeps its exact side") {
    given Decoder[UserId] = Decoder[Long].map(UserId.apply)
    given Encoder[UserId] = Encoder.checkedLong.contramap(_.value)
    type Choice = Either[Double, UserId]
    val schema = Schema.createUnion(AvroSchema[Int], AvroSchema[Double])
    val reader = Decoder[Choice].strict
    val amount = rawBytes { out => out.writeIndex(1); out.writeDouble(2.5) }
    check(Encoder[Choice], reader, schema, Right(UserId(7)), Array[Byte](0, 14))
    check(Encoder[Choice], reader, schema, Left(2.5), amount)

    val file = new ByteArrayOutputStream()
    val history = List[Either[Int, Double]](Left(7), Right(2.5))
    Using.resource(AvroOutputStream.data[Either[Int, Double]].to(file).build())(_.write(history))
    val stream = AvroInputStream.data[Choice].from(file.toByteArray).build
    Using.resource(stream)(_.iterator.toList) shouldBe List(Right(UserId(7)), Left(2.5))

    type Mirror = Either[UserId, Double]
    val reversed = Schema.createUnion(AvroSchema[Double], AvroSchema[Int])
    val second = rawBytes { out => out.writeIndex(0); out.writeDouble(2.5) }
    check(Encoder[Mirror], Decoder[Mirror], reversed, Left(UserId(7)), Array[Byte](2, 14))
    check(Encoder[Mirror], Decoder[Mirror], reversed, Right(2.5), second)
  }

  test("reversed widening requires a plain source and an impossible positional assignment") {
    given Decoder[UserId] = Decoder[Long].map(UserId.apply)
    val reader = Decoder[Either[Double, UserId]]
    val bothWiden = Schema.createUnion(AvroSchema[Long], AvroSchema[Int])
    val first = Array[Byte](0, 14)
    val second = Array[Byte](2, 18)
    generic(reader, bothWiden, first) shouldBe Left(7.0)
    direct(reader, bothWiden, first) shouldBe Left(7.0)
    generic(reader, bothWiden, second) shouldBe Right(UserId(9))
    direct(reader, bothWiden, second) shouldBe Right(UserId(9))

    val logical = Schema.createUnion(AvroSchema[LocalDate], AvroSchema[Double])
    intercept[Avro4sDecodingException](generic(reader, logical, first))
    intercept[Avro4sDecodingException](direct(reader, logical, first))
  }

  test("an opaque decoder cannot make the floating side claim its long payload") {
    given Encoder[UserId] = Encoder[Long].contramap(_.value)
    given Decoder[UserId] = new Decoder[UserId] {
      def decode(schema: Schema): Any => UserId = Decoder[Long].decode(schema).andThen(UserId.apply)
    }
    type Choice = Either[Double, UserId]
    val schema = Schema.createUnion(AvroSchema[Long], AvroSchema[Double])
    val reader = Decoder[Choice]
    val exact = rawBytes { out => out.writeIndex(1); out.writeDouble(2.5) }
    check(Encoder[Choice], reader, schema, Left(2.5), exact)
    val hidden = write(Encoder[Choice], schema, Right(UserId(7)))
    intercept[Avro4sDecodingException](generic(reader, schema, hidden))
    intercept[Avro4sDecodingException](direct(reader, schema, hidden))
  }

  test("a Long retains its exact value beside a hand-written int decoder in a reversed union") {
    given Decoder[Quantity] = new Decoder[Quantity] {
      def decode(schema: Schema): Any => Quantity = { case n: Int => Quantity(n) }
    }
    val union = Schema.createUnion(AvroSchema[Int], AvroSchema[Long])
    val schema = SchemaBuilder.record("Reading").fields().requiredInt("id")
      .name("amount").`type`(union).noDefault().endRecord()
    val bytes = Array[Byte](2, 2, 18)
    for (reader <- List(Decoder[Reading], Decoder[Reading].strict)) {
      generic(reader, schema, bytes) shouldBe Reading(1, Left(9L))
      direct(reader, schema, bytes) shouldBe Reading(1, Left(9L))
    }
  }

  test("a Long can widen an int without claiming a hand-written decoder's timestamp") {
    given Decoder[Instant] = new Decoder[Instant] {
      def decode(schema: Schema): Any => Instant = { case millis: Long => Instant.ofEpochMilli(millis) }
    }
    val schema = Schema.createUnion(AvroSchema[Int], AvroSchema[Instant])
    val reader = Decoder[Either[Long, Instant]]
    val number = Array[Byte](0, 18)
    val timestamp = Array[Byte](2, 18)
    generic(reader, schema, number) shouldBe Left(9L)
    direct(reader, schema, number) shouldBe Left(9L)
    generic(reader, schema, timestamp) shouldBe Right(Instant.ofEpochMilli(9L))
    direct(reader, schema, timestamp) shouldBe Right(Instant.ofEpochMilli(9L))
  }

  test("a mapped Long can widen its own int while an opaque Long keeps the other branch") {
    given Decoder[UserId] = Decoder[Long].map(UserId.apply)
    given Decoder[ManualId] = new Decoder[ManualId] {
      def decode(schema: Schema): Any => ManualId = { case n: Long => ManualId(n) }
    }
    val schema = Schema.createUnion(AvroSchema[Int], AvroSchema[Long])
    val reader = Decoder[Either[UserId, ManualId]].strict
    val first = Array[Byte](0, 14)
    val second = Array[Byte](2, 18)
    generic(reader, schema, first) shouldBe Left(UserId(7))
    direct(reader, schema, first) shouldBe Left(UserId(7))
    generic(reader, schema, second) shouldBe Right(ManualId(9))
    direct(reader, schema, second) shouldBe Right(ManualId(9))

    // A hand-written left side may legitimately consume the long itself.
    val mirror = Decoder[Either[ManualId, Long]]
    val swapped = Schema.createUnion(AvroSchema[Long], AvroSchema[Int])
    generic(mirror, swapped, first) shouldBe Left(ManualId(7))
    direct(mirror, swapped, first) shouldBe Left(ManualId(7))
    generic(mirror, swapped, second) shouldBe Right(9L)
    direct(mirror, swapped, second) shouldBe Right(9L)
  }

  test("a hand-built int without an int branch can still widen to long") {
    type Choice = Either[String, Long]
    Decoder[Choice].decode(AvroSchema[Choice])(7) shouldBe Right(7L)
  }

  test("one exact match on the opposite side does not reverse a checked Long and a wrapper") {
    val id = Schema.create(Schema.Type.LONG)
    val number = Schema.create(Schema.Type.INT)
    given Encoder[UserId] = Encoder.LongEncoder.contramap(_.value)
    given Decoder[UserId] = Decoder[Long].map(UserId.apply)
    given Encoder[Long] = Encoder.checkedLong
    given SchemaFor[Long] = SchemaFor[Long](number)
    given SchemaFor[UserId] = SchemaFor[UserId](id)
    type Choice = Either[UserId, Long]
    val schema = Schema.createUnion(id, number)
    val named = EitherCodec.byName[UserId, Long]
    for ((encoder, decoder) <- List((Encoder[Choice], Decoder[Choice]), (named, named))) {
      check(encoder, decoder, schema, Left(UserId(7)), Array[Byte](0, 14))
      check(encoder, decoder, schema, Right(7L), Array[Byte](2, 14))
    }
  }

  test("both branches can widen positionally when the writer lists int then long") {
    val schema = Schema.createUnion(AvroSchema[Int], AvroSchema[Long])
    val reader = Decoder[Either[Long, Double]].strict
    for ((bytes, expected) <- List(Array[Byte](0, 14) -> Left(7L), Array[Byte](2, 18) -> Right(9.0))) {
      generic(reader, schema, bytes) shouldBe expected
      direct(reader, schema, bytes) shouldBe expected
    }
  }

  test("an old optional int retains the 5.x Long preference when only the header is known") {
    val file = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.data[Option[Int]].to(file).build())(_.write(Some(7)))
    def checkHeader[T: Decoder: TypeGuardedDecoding](): Unit = {
      val stream = AvroInputStream.data[Either[Long, T]].from(file.toByteArray).build
      Using.resource(stream)(_.iterator.toList) shouldBe List(Left(7L))
    }
    checkHeader[Double]()
    checkHeader[Float]()
  }

  test("only selecting an incompatible raw time branch fails, including in an optional list element") {
    val wrong = AvroSchema[java.time.Instant]
    val text = AvroSchema[String]
    val choice = Schema.createUnion(text, wrong)
    val either = Decoder[Either[String, LocalTime]]
    intercept[Avro4sConfigurationException](either.decode(choice))
    intercept[Avro4sConfigurationException](either.directReader(choice))
    val element = Schema.createUnion(Schema.create(Schema.Type.NULL), wrong, text)
    val written = SchemaBuilder.record("Times").fields().name("values").`type`(Schema.createArray(element)).noDefault().endRecord()
    val row = new GenericData.Record(written)
    val read = Decoder[Times].strict.decode(AvroSchema[Times])
    row.put(0, java.util.Arrays.asList[AnyRef](null, "42"))
    read(row) shouldBe Times(List(None, Some(Left("42"))))
    row.put(0, java.util.List.of(Long.box(7)))
    intercept[Avro4sConfigurationException](read(row))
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

  test("opting in to scalar Integer boxes cannot make narrow values borrow a logical int") {
    def reject[T](value: T, narrow: Encoder[T]): Unit = {
      given Encoder[T] = narrow
      type Choice = Either[T, Long]
      val schema = Schema.createUnion(AvroSchema[Long], AvroSchema[LocalDate])
      val encoder = Encoder[Choice]
      intercept[org.apache.avro.AvroRuntimeException](write(encoder, schema, Left(value)))
      intercept[org.apache.avro.AvroRuntimeException](rawBytes(encoder.directWriter(schema).write(Left(value), _)))
      // Plain reversed branches remain usable.
      val plain = Schema.createUnion(AvroSchema[Long], AvroSchema[Int])
      write(encoder, plain, Left(value)) shouldBe Array[Byte](2, 14)
      rawBytes(encoder.directWriter(plain).write(Left(value), _)) shouldBe Array[Byte](2, 14)
    }
    reject(7.toShort, Encoder.shortAsInt)
    reject(7.toByte, Encoder.byteAsInt)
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
