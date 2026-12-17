package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic}
import com.sksamuel.avro4s.codecs.DirectEncodeFixtures.{directBytes, genericBytes}
import org.apache.avro.{AvroTypeException, LogicalTypes, Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericDatumReader, GenericRecord}
import org.apache.avro.io.DecoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.sql.{Date, Timestamp}
import java.time.{Instant, LocalDateTime, LocalTime, OffsetDateTime}

object EncodedDefaultTest {
  case class Times(id: Int,
                   timestamp: Timestamp = Timestamp.valueOf("2000-01-02 03:04:05.123"),
                   date: Date = Date.valueOf("1969-12-30"),
                   offset: OffsetDateTime = OffsetDateTime.parse("2010-02-03T04:05:06.789+01:30"),
                   at: LocalDateTime = LocalDateTime.parse("1969-12-31T23:59:59.999999999"),
                   time: Option[LocalTime] = Some(LocalTime.of(1, 2, 3, 456789123)))

  enum Colour {
    @AvroName("SCARLET") case Red
    case Blue
  }

  case class Tuples(id: Int, pair: Option[(Int, Int)] = Some((1, 2)),
                    triple: (Int, Colour, String) = (3, Colour.Red, "ok"))
  case class WrongSide(id: Int, pair: (String, Either[Int, Long]) = ("wrong", Right(1L)))
  case class Renamed(@AvroName("full_name") name: String)
  case class Names(id: Int, entry: Renamed = Renamed("Ada"))
  case class Age(value: Short)
  given SchemaFor[Age] = SchemaFor[Short].forType[Age].withEncoderDefaults
  given Encoder[Age] = Encoder[Short].contramap(a => (a.value + 3).toShort)
  given Decoder[Age] = Decoder[Short].map(n => Age((n - 3).toShort))
  case class Ages(id: Int, first: Age = Age(4), others: List[Age] = List(Age(7)))
  case class Code(text: String)
  given Encoder[Code] = Encoder[String].contramap(_.text)
  given Decoder[Code] = Decoder[String].map(Code.apply)
  given SchemaFor[Code] = SchemaFor[String].forType[Code].withEncoderDefaults
  case class Item(id: Int, @AvroFixed(2) code: Code = Code("é"))
  case class Choice(value: Either[String, Int])
  given Encoder[Choice] = Encoder[Either[String, Int]].contramap(_.value)
  given Decoder[Choice] = Decoder[Either[String, Int]].map(Choice.apply)
  given SchemaFor[Choice] = SchemaFor[Either[String, Int]].forType[Choice].withEncoderDefaults
  case class Choices(id: Int, choice: Choice = Choice(Right(7)), nested: List[Choice] = List(Choice(Right(9))))

  case class Label(@AvroName("color") colour: Colour)
  case class Packed(numbers: Map[String, List[BigDecimal]], labels: List[Label])
  case class Boxes(id: Int, box: Packed = Packed(Map("a" -> List(BigDecimal("-1.25"))), List(Label(Colour.Red))))
  case class Count(id: Int, total: Option[Int] = Some(7))
  case class Total(id: Int, amount: BigDecimal = BigDecimal("12.3456"))
  case class Report(id: Int, counts: List[Count] = List(Count(2)), note: Option[String] = Some("hello"),
                    choice: Option[Either[String, Int]] = Some(Right(4)))
  case class Bounds(epoch: Instant = Instant.EPOCH, min: Instant = Instant.MIN, max: Instant = Instant.MAX)
  case class Pair(id: Int, pair: (Int, String) = (1, "a"))
  case class Pairs(id: Int, pair: Option[(Int, Int)] = Some((1, 2)), arrow: Option[(Int, Int)] = Some(1 -> 2))
  case class Invalid(@AvroFixed(4) note: Option[String] = Some("abcd"))
  case class FixedCodes(id: Int,
                        @AvroFixed(3) codeList: List[Byte] = List(65, 66, 67),
                        @AvroFixed(3) codeVector: Vector[Byte] = Vector(-1, 0, 1),
                        @AvroFixed(3) codeSeq: Seq[Byte] = Seq(0, -128, 127))
  case class NestedCodes(id: Int, codes: FixedCodes = FixedCodes(2))
  case class UserId(value: Long)
  case class Account(id: Int, owner: UserId = UserId(7))
  sealed trait Pay
  case class Card(number: String) extends Pay
  case class Cash(note: String) extends Pay
  case class Bill(id: Int, pay: Pay = Card("4111"))
}

class EncodedDefaultTest extends AnyFunSuite with Matchers {
  import EncodedDefaultTest.{given, *}

  // Let Avro parse the exported schema and supply each missing field. That
  // catches defaults that look valid until the reader selects a union branch.
  private def oldRecord(reader: Schema): GenericRecord = {
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val data = DecoderFactory.get().binaryDecoder(Array[Byte](2), null)
    new GenericDatumReader[GenericRecord](writer, reader).read(null, data)
  }

  private def read[T: Decoder](schema: Schema): T = {
    val reader = new Schema.Parser().parse(schema.toString)
    Decoder[T].strict.decode(reader)(oldRecord(reader))
  }

  private def checkBytes[T: Encoder: Decoder](schema: Schema, value: T): Array[Byte] = {
    val bytes = genericBytes(Encoder[T], schema, value)
    directBytes(Encoder[T], schema, value) shouldBe bytes
    generic(Decoder[T].strict, schema, bytes) shouldBe value
    direct(Decoder[T].strict, schema, bytes) shouldBe value
    bytes
  }

  test("plain long and timestamp-millis type changes retain the 5.x Instant defaults") {
    val raw = SchemaFor[Long].forType[Instant]
    val millis = SchemaFor[Long].map[Instant](_ => LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG)))
    for (target <- List(raw, millis)) {
      given SchemaFor[Instant] = target
      val schema = AvroSchema[Bounds]
      schema.getField("epoch").defaultVal() shouldBe Long.box(0)
      schema.getField("min").defaultVal() shouldBe Long.box(Long.MinValue)
      schema.getField("max").defaultVal() shouldBe Long.box(Long.MaxValue)
    }
  }

  test("Avro supplies the default in the namespace of the transformed union") {
    given SchemaFor[Pay] = SchemaFor.derived[Pay].map[Pay](SchemaHelper.overrideNamespace(_, "custom.ns"))
    val schema = new Schema.Parser().parse(AvroSchema[Bill].toString)
    val pay = oldRecord(schema).get("pay").asInstanceOf[GenericRecord]
    pay.getSchema.getFullName shouldBe "custom.ns.Card"
    pay.get("number").toString shouldBe "4111"
  }

  test("unrelated unions with the same short names and fields cannot bind Scala subtypes") {
    val foreign = SchemaHelper.overrideNamespace(AvroSchema[Pay], "foreign")
    val encoder = Encoder[Pay]
    val decoder = Decoder[Pay]
    intercept[Avro4sConfigurationException](encoder.encode(foreign))
    intercept[Avro4sConfigurationException](encoder.directWriter(foreign))
    intercept[Avro4sConfigurationException](decoder.decode(foreign))
    intercept[Avro4sConfigurationException](decoder.directReader(foreign))
  }

  test("a mapped tuple keeps the mapped field names through a second schema transform") {
    val mapper = new FieldMapper { override def to(name: String): String = "f" + name }
    val mapped = SchemaFor[(Int, String)].withFieldMapper(mapper).withNullFirst
    given SchemaFor[Pair] = {
      given pair: SchemaFor[(Int, String)] = mapped
      SchemaFor.derived[Pair]
    }
    val schema = new Schema.Parser().parse(AvroSchema[Pair].toString)
    read[Pair](schema) shouldBe Pair(1)
    checkBytes(schema, Pair(2, (3, "a"))) shouldBe Array[Byte](4, 6, 2, 97)
  }

  test("equal optional tuples keep the historical record-first tags under JVM specialization") {
    val schema = AvroSchema[Pairs]
    schema.getField("pair").schema() shouldBe schema.getField("arrow").schema()
    read[Pairs](schema) shouldBe Pairs(1)
    checkBytes(schema, Pairs(1)) shouldBe Array[Byte](2, 0, 2, 4, 0, 2, 4)
    checkBytes(schema, Pairs(1, None, None)) shouldBe Array[Byte](2, 2, 2)
  }

  test("a default selects one record without dropping another with the same short name") {
    val a = SchemaBuilder.record("A").namespace("one").fields().requiredInt("id").endRecord()
    val b = SchemaBuilder.record("A").namespace("two").fields().requiredInt("id").endRecord()
    val union = Schema.createUnion(a, b)
    val default = CustomUnionDefault("two.A", new java.util.LinkedHashMap[String, Any]())
    SchemaHelper.moveDefaultToHead(union, default).getTypes shouldBe java.util.List.of(b, a)
  }

  test("invalid fixed defaults identify the field") {
    intercept[AvroTypeException](AvroSchema[Invalid]).getMessage should include("Invalid.note")
  }

  test("fixed byte collections preserve 5.x wire bytes and mapped nested defaults") {
    val schema = AvroSchema[FixedCodes]
    read[FixedCodes](schema) shouldBe FixedCodes(1)
    val payload = Array[Byte](65, 66, 67, -1, 0, 1, 0, -128, 127)
    checkBytes(schema, FixedCodes(1)) shouldBe (Array[Byte](2) ++ payload)

    val mapped = SchemaFor[FixedCodes].withFieldMapper(SnakeCase).withNullFirst
    val nested = {
      given SchemaFor[FixedCodes] = mapped
      AvroSchema[NestedCodes]
    }
    read[NestedCodes](nested) shouldBe NestedCodes(1)
    checkBytes(nested, NestedCodes(1)) shouldBe (Array[Byte](2, 4) ++ payload)
  }

  test("a scalar wrapper default identifies the field and the encoder opt-in") {
    given SchemaFor[UserId] = SchemaFor[Long].forType[UserId]
    val error = intercept[AvroTypeException](AvroSchema[Account])
    error.getMessage should include("Account.owner")
    error.getMessage should include(".withEncoderDefaults")
    error.getCause shouldBe a[org.apache.avro.AvroRuntimeException]
  }

  test("temporal defaults use the field units, including a custom time-millis schema") {
    read[Times](AvroSchema[Times]) shouldBe Times(1)
    val millis = LogicalTypes.timeMillis().addToSchema(Schema.create(Schema.Type.INT))
    val reader = {
      given SchemaFor[LocalTime] = SchemaFor[LocalTime](millis)
      AvroSchema[Times]
    }
    read[Times](reader) shouldBe Times(1, time = Some(LocalTime.of(1, 2, 3, 456000000)))
  }

  test("tuple defaults retain the record name, derived enum symbols and Either safeguards") {
    read[Tuples](AvroSchema[Tuples]) shouldBe Tuples(1)
    intercept[AvroTypeException](AvroSchema[WrongSide])
  }

  test("same-type schema mapping retains renamed fields and explicit default converters") {
    given SchemaFor[Renamed] = SchemaFor.derived[Renamed].map[Renamed](s =>
      com.sksamuel.avro4s.avroutils.SchemaHelper.mapNames(s, PascalCase))
    read[Names](AvroSchema[Names]) shouldBe Names(1)
    val text = SchemaFor[String](Schema.create(Schema.Type.STRING), v => "custom-" + v)
    val mapped = text.map[String](identity).withEncoderDefaults
    mapped.nestedDefault("a", mapped.schema) shouldBe "custom-a"
  }

  test("explicit encoder defaults use the wrapper's contramap for scalar and nested defaults") {
    val schema = AvroSchema[Ages]
    schema.getField("first").defaultVal() shouldBe Int.box(7)
    read[Ages](schema) shouldBe Ages(1)
  }

  test("encoder defaults honor a field's fixed storage override, including multibyte text") {
    val schema = AvroSchema[Item]
    val row = Encoder[Item].encode(schema)(Item(1))
    val written = Decoder[Item].strict.decode(schema)(row)
    written shouldBe Item(1)
    read[Item](schema) shouldBe written
  }

  test("a wrapper around an Either retains its declared branch order for defaults and writes") {
    val schema = AvroSchema[Choices]
    schema.getField("choice").schema().getIndexNamed("int") shouldBe 1
    read[Choices](schema) shouldBe Choices(1)
    val value = Choices(2, Choice(Left("ok")))
    Decoder[Choices].strict.decode(schema)(Encoder[Choices].encode(schema)(value)) shouldBe value
  }

  test("a mapped field uses the final decimal scale, and optional encoders keep the 5.x tags") {
    val scale4 = LogicalTypes.decimal(8, 4).addToSchema(Schema.create(Schema.Type.BYTES))
    given SchemaFor[BigDecimal] = new BigDecimalSchemaFor(ScalePrecision.default)
      .withFieldMapper(SnakeCase).map[BigDecimal](_ => scale4)
    read[Total](AvroSchema[Total]) shouldBe Total(1)
    val original = SchemaFor[Option[Int]]
    val encoded = {
      given SchemaFor[Option[Int]] = original.withEncoderDefaults
      AvroSchema[Count]
    }
    encoded.getField("total").schema().getIndexNamed("int") shouldBe 0
    read[Count](encoded) shouldBe Count(1)
  }

  test("encoder defaults convert records, maps, collections and decimal bytes to schema JSON") {
    given SchemaFor[Packed] = SchemaFor.derived[Packed].withEncoderDefaults
    val schema = AvroSchema[Boxes]
    schema.toString should include(""""labels":[{"color":"SCARLET"}]""")
    read[Boxes](schema) shouldBe Boxes(1)
    val union = SchemaFor[Either[Int, Long]].withEncoderDefaults
    intercept[AvroTypeException](union.nestedDefault(Right(1L), union.schema))
  }

  test("null-first ordering is opt-in, recursive and preserves non-null order and reader defaults") {
    val original = SchemaFor[Report]
    val ordered = original.withNullFirst
    val stable = ordered.schema
    ordered.schema should be theSameInstanceAs stable
    val nullable = stable.getField("counts").schema().getElementType.getField("total").schema()
    nullable.getTypes.get(0).getType shouldBe Schema.Type.NULL
    stable.getField("note").schema().getTypes.get(0).getType shouldBe Schema.Type.NULL
    stable.getField("choice").schema() shouldBe AvroSchema[Option[Either[String, Int]]]
    original.schema.getField("note").schema().getTypes.get(0).getType shouldBe Schema.Type.STRING
    read[Report](stable) shouldBe Report(1)
  }

  test("schema-only type changes work without an encoder and keep the 5.x entry points") {
    final class Opaque
    val schema = SchemaFor[Int]
    schema.forType[Opaque].schema shouldBe schema.schema
    val api = classOf[SchemaFor[?]]
    api.getMethod("forType").invoke(schema).asInstanceOf[SchemaFor[?]].schema shouldBe schema.schema
    val identitySchema: Schema => Schema = identity
    api.getMethod("map", classOf[Function1[?, ?]]).invoke(schema, identitySchema)
      .asInstanceOf[SchemaFor[?]].schema shouldBe schema.schema
  }
}
