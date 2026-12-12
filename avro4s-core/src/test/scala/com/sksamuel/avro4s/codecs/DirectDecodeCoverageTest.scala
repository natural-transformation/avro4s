package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{LogicalTypes, Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.{OffsetDateTime, ZoneOffset}
import java.util.UUID

object DirectDecodeCoverageTest {
  case class Wide25(f01: Int, f02: Long, f03: String, f04: Double, f05: Boolean, f06: Int, f07: Long, f08: String,
                    f09: Double, f10: Boolean, f11: Int, f12: Long, f13: String, f14: Double, f15: Boolean,
                    f16: Int, f17: Long, f18: String, f19: Double, f20: Boolean, f21: Int, f22: Long,
                    f23: Option[String], f24: List[Int], f25: Map[String, Int])
  enum Colour:
    case Red, Green, Blue
  case class WithEnum(colour: Colour, colours: List[Colour], maybe: Option[Colour])
  case class Inner(name: Option[String], values: List[Option[Int]])
  case class Nested(inner: Option[Inner], inners: Option[List[Option[Inner]]], deep: Option[Map[String, Option[Inner]]])
  case class Sets(ints: Set[Int], strings: Set[String], records: Set[Inner])
  case class Vectors(ints: Vector[Int], strings: Vector[String])
  case class Lists(ints: List[Int], strings: Seq[String])
  case class Custom(value: String)
  case class WithCustoms(one: Custom, option: Option[Custom], list: List[Custom], map: Map[String, Custom])
  sealed trait Animal
  case class Dog(name: String) extends Animal
  case class Cat(lives: Int) extends Animal
  case class Zoo(main: Animal, all: List[Animal])
  case class Mapped(doubled: Int)

  // Share derivations with the property tests. Each check still prepares its own functions.
  private[codecs] object Shared {
    given SchemaFor[Inner] = SchemaFor.derived[Inner]
    given Encoder[Inner] = Encoder.derived[Inner]
    given Decoder[Inner] = Decoder.derived[Inner]
    given SchemaFor[Colour] = SchemaFor.derived[Colour]
    given Encoder[Colour] = Encoder.derived[Colour]
    given Decoder[Colour] = Decoder.derived[Colour]
    given SchemaFor[Animal] = SchemaFor.derived[Animal]
    given Encoder[Animal] = Encoder.derived[Animal]
    given Decoder[Animal] = Decoder.derived[Animal]
    given SchemaFor[Vectors] = SchemaFor.derived[Vectors]
    given Encoder[Vectors] = Encoder.derived[Vectors]
    given Decoder[Vectors] = Decoder.derived[Vectors]
  }
}

/**
  * Every built-in decoder against the generic path, on the same bytes. Values are written
  * with the generic encoder, once in one block and once in blocks of a few entries.
  */
class DirectDecodeCoverageTest extends AnyFunSuite with Matchers {
  import DirectDecodeCoverageTest.*
  import DirectDecodeSupport.*

  import DirectDecodeCoverageTest.Shared.given

  private def check[T](values: T*)(using schemaFor: SchemaFor[T], encoder: Encoder[T], decoder: Decoder[T]): Unit = {
    val schema = schemaFor.schema
    for (value <- values; blockSize <- List(0, 64)) {
      val (g, d) = both(value, schema, encoder, decoder, blockSize)
      d shouldBe g
    }
  }

  /** Raw bytes of one datum, decoded both ways; outcomes compared, including failures. */
  private def sameOutcome[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): Unit =
    outcome(normalize(direct(decoder, schema, bytes))) shouldBe outcome(normalize(generic(decoder, schema, bytes)))

  private def encodeWith(write: org.apache.avro.io.Encoder => Unit): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val enc = EncoderFactory.get().directBinaryEncoder(out, null)
    write(enc)
    enc.flush()
    out.toByteArray
  }

  test("a record with more than 22 fields") {
    check(Wide25(1, 2L, "3", 4.0, true, 6, 7L, "8", 9.5, false, 11, 12L, "13", 14.25, true, 16, 17L, "18", 19.0,
      false, 21, 22L, Some("23"), List(24, 25), Map("a" -> 1, "b" -> 2)))
  }

  test("Scala 3 enums, alone and inside collections and options") {
    check(WithEnum(Colour.Red, Nil, None), WithEnum(Colour.Blue, List(Colour.Green, Colour.Red), Some(Colour.Blue)))
  }

  test("nested options of records, lists and maps") {
    check(
      Nested(None, None, None),
      Nested(Some(Inner(None, Nil)), Some(List(None, Some(Inner(Some("x"), List(Some(1), None))))),
        Some(Map("k" -> None, "l" -> Some(Inner(Some(""), List(None)))))))
  }

  private val sizes = List(0, 1, 2, 3, 4, 5, 31, 32, 33, 64, 100)

  test("sets of every size") {
    check(sizes.map(n => Sets((1 to n).toSet, (1 to n).map(_.toString).toSet,
      (1 to (n min 5)).map(i => Inner(Some(i.toString), Nil)).toSet))*)
  }

  test("vectors of every size around the inline limit of 32") {
    check(sizes.map(n => Vectors(Vector.tabulate(n)(identity), Vector.tabulate(n)(_.toString)))*)
  }

  test("lists of every size around the inline limit of 4") {
    check(sizes.map(n => Lists(List.tabulate(n)(identity), Seq.tabulate(n)(_.toString)))*)
  }

  test("vectors and lists split into many blocks") {
    val schema = AvroSchema[Vectors]
    for (n <- List(1, 5, 31, 32, 33, 70); blockSize <- List(1, 2, 7)) {
      val (g, d) = both(Vectors(Vector.tabulate(n)(identity), Vector.tabulate(n)(_.toString)), schema,
        Encoder[Vectors], Decoder[Vectors], blockSize)
      d shouldBe g
    }
  }

  test("decimals of every byte length, as BYTES and as FIXED") {
    val decoder = Decoder[BigDecimal]
    for (length <- 0 to 20) {
      val bytesSchema = LogicalTypes.decimal(48, 2).addToSchema(SchemaBuilder.builder().bytesType())
      val unscaled = Array.tabulate[Byte](length)(i => (if (i == 0) -7 else 31 * i).toByte)
      sameOutcome(decoder, bytesSchema, encodeWith(_.writeBytes(unscaled)))
      if (length > 0) {
        // The largest precision a fixed of this size can hold, as Avro checks it.
        val precision = math.floor(math.log10(2) * (8 * length - 1)).toInt
        val fixedSchema = LogicalTypes.decimal(precision, math.min(3, precision)).addToSchema(SchemaBuilder.fixed(s"Dec$length").size(length))
        sameOutcome(decoder, fixedSchema, encodeWith(_.writeFixed(unscaled)))
      }
    }
    val stringSchema = SchemaBuilder.builder().stringType()
    for (text <- List("1.50", "-0", "1e10", "not a number"))
      sameOutcome(decoder, stringSchema, encodeWith(_.writeString(text)))
  }

  test("OffsetDateTime texts, common and not") {
    val schema = SchemaBuilder.builder().stringType()
    for (text <- List("2020-01-01T01:01:01Z", "2020-01-01T01:01:01.123456789+02:00", "2020-01-01T01:01+05:30",
      "2020-01-01T01:01:01-00:00", "+12020-01-01T01:01:01Z", "2020-13-01T01:01:01Z", "garbage", ""))
      sameOutcome(Decoder[OffsetDateTime], schema, encodeWith(_.writeString(text)))
    check(OffsetDateTime.of(2021, 3, 4, 5, 6, 7, 8, ZoneOffset.ofHoursMinutes(-3, -30)))
  }

  test("UUID texts, canonical and not") {
    val schema = LogicalTypes.uuid().addToSchema(SchemaBuilder.builder().stringType())
    for (text <- List("123e4567-e89b-12d3-a456-426614174000", "123E4567-E89B-12D3-A456-426614174000",
      "1-2-3-4-5", "00000000-0000-0000-0000-000000000000", "123e4567e89b12d3a456426614174000", "zzzz", ""))
      sameOutcome(Decoder[UUID], schema, encodeWith(_.writeString(text)))
  }

  test("fixed bytes, byte buffers, Utf8 and CharSequence are fresh objects on every read") {
    val fixed = SchemaBuilder.fixed("Four").size(4)
    val bytes = encodeWith(_.writeFixed(Array[Byte](1, 2, 3, 4)))
    sameOutcome(Decoder[Array[Byte]], fixed, bytes)
    sameOutcome(Decoder[ByteBuffer], fixed, bytes)
    val arrayReader = Decoder[Array[Byte]].directReader(fixed)
    val a1 = arrayReader.read(DecoderFactory.get().binaryDecoder(bytes, null))
    (a1 eq arrayReader.read(DecoderFactory.get().binaryDecoder(bytes, null))) shouldBe false
    val bufferReader = Decoder[ByteBuffer].directReader(fixed)
    val b1 = bufferReader.read(DecoderFactory.get().binaryDecoder(bytes, null))
    (b1 eq bufferReader.read(DecoderFactory.get().binaryDecoder(bytes, null))) shouldBe false
    val text = encodeWith(_.writeString("héllo"))
    val stringSchema = SchemaBuilder.builder().stringType()
    sameOutcome(Decoder[CharSequence], stringSchema, text)
    val csReader = Decoder[CharSequence].directReader(stringSchema)
    val c1 = csReader.read(DecoderFactory.get().binaryDecoder(text, null))
    c1 shouldBe a[Utf8]
    (c1 eq csReader.read(DecoderFactory.get().binaryDecoder(text, null))) shouldBe false
    // With avro.java.string = String the generic path reads a String, and so does the direct path.
    val javaString = SchemaBuilder.builder().stringType()
    GenericData.setStringType(javaString, GenericData.StringType.String)
    sameOutcome(Decoder[CharSequence], javaString, text)
    sameOutcome(Decoder[Utf8], javaString, text)
  }

  test("map-ped decoders, including a failing function") {
    given Decoder[Mapped] = Decoder[Int].map(i => if (i < 0) throw new IllegalArgumentException(s"negative $i") else Mapped(i * 2))
    val schema = SchemaBuilder.builder().intType()
    for (i <- List(0, 21, -1)) sameOutcome(Decoder[Mapped], schema, encodeWith(_.writeInt(i)))
  }

  test("custom decoders nested in records, options, lists, maps and unions") {
    given Encoder[Custom] = Encoder[String].contramap[Custom](_.value)
    given SchemaFor[Custom] = SchemaFor[String].forType[Custom]
    given Decoder[Custom] = new Decoder[Custom] {
      override def decode(schema: Schema): Any => Custom = value =>
        if (value.toString == "bad") throw new IllegalStateException("bad custom") else Custom("custom:" + value)
    }
    // One summon of each derived typeclass, shared below.
    val schemaFor = SchemaFor[WithCustoms]
    val encoder = Encoder[WithCustoms]
    val decoder = Decoder[WithCustoms]
    check(WithCustoms(Custom("a"), None, Nil, Map.empty), WithCustoms(Custom("b"), Some(Custom("c")),
      List(Custom("d"), Custom("")), Map("x" -> Custom("y"), "z" -> Custom("w"))))(using schemaFor, encoder, decoder)
    val bad = write(encoder, schemaFor.schema, WithCustoms(Custom("a"), Some(Custom("bad")), Nil, Map.empty))
    outcome(direct(decoder, schemaFor.schema, bad)) shouldBe outcome(generic(decoder, schemaFor.schema, bad))
  }

  test("sealed trait unions of records") {
    check(Zoo(Dog("rex"), Nil), Zoo(Cat(9), List(Dog("a"), Cat(1), Dog(""))))
  }

  test("a PreparedDecoder reads like the decoder it wraps") {
    val schema = AvroSchema[Zoo]
    val bytes = write(Encoder[Zoo], schema, Zoo(Cat(3), List(Dog("d"))))
    val wrapper = new PreparedDecoder(Decoder[Zoo], schema)
    normalize(direct(wrapper, schema, bytes)) shouldBe normalize(generic(Decoder[Zoo], schema, bytes))
  }

  test("maps with invalid UTF-8 keys keep the generic iteration order and values") {
    val schema = SchemaBuilder.map().values().intType()
    // 0xC3 alone, 0xFF and 0xC0 0x80 are invalid UTF-8; several decode to the same String "�".
    val keys = List(Array[Byte](0xc3.toByte), Array[Byte](0xff.toByte), Array[Byte](0xc0.toByte, 0x80.toByte),
      "�".getBytes("UTF-8"), "ok".getBytes("UTF-8"), Array[Byte](0x61, 0xff.toByte))
    for (size <- 1 to keys.length; rotation <- keys.indices) {
      val entries = (keys.drop(rotation) ++ keys.take(rotation)).take(size).zipWithIndex
      val bytes = encodeWith { enc =>
        enc.writeMapStart()
        enc.setItemCount(entries.size.toLong)
        entries.foreach { (key, value) => enc.startItem(); enc.writeString(new Utf8(key)); enc.writeInt(value) }
        enc.writeMapEnd()
      }
      sameOutcome(Decoder[Map[String, Int]], schema, bytes)
    }
  }

  test("map values that fail throw the first failure in the generic iteration order") {
    val schema = SchemaBuilder.map().values(LogicalTypes.uuid().addToSchema(SchemaBuilder.builder().stringType()))
    val good = "123e4567-e89b-12d3-a456-426614174000"
    for (badKeys <- List(List("a"), List("a", "b"), List("q", "c", "z")); size <- List(3, 6, 20)) {
      val entries = (0 until size).map(i => s"k$i") ++ badKeys
      val bytes = encodeWith { enc =>
        enc.writeMapStart()
        enc.setItemCount(entries.size.toLong)
        entries.foreach { key => enc.startItem(); enc.writeString(key); enc.writeString(if (badKeys.contains(key)) s"bad-$key" else good) }
        enc.writeMapEnd()
      }
      sameOutcome(Decoder[Map[String, UUID]], schema, bytes)
    }
  }
}
