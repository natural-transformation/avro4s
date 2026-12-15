package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroTypeException, LogicalTypes, Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericDatumReader, GenericRecord}
import org.apache.avro.io.DecoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.sql.{Date, Timestamp}
import java.time.{LocalDateTime, LocalTime, OffsetDateTime}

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
  given SchemaFor[Age] = SchemaFor[Short].forType[Age]
  given Encoder[Age] = Encoder[Short].contramap(a => (a.value + 3).toShort)
  given Decoder[Age] = Decoder[Short].map(n => Age((n - 3).toShort))
  case class Ages(id: Int, first: Age = Age(4), others: List[Age] = List(Age(7)))
  case class Code(text: String)
  given Encoder[Code] = Encoder[String].contramap(_.text)
  given Decoder[Code] = Decoder[String].map(Code.apply)
  given SchemaFor[Code] = SchemaFor[String].forType[Code]
  case class Item(id: Int, @AvroFixed(2) code: Code = Code("é"))
  case class Choice(value: Either[String, Int])
  given Encoder[Choice] = Encoder[Either[String, Int]].contramap(_.value)
  given Decoder[Choice] = Decoder[Either[String, Int]].map(Choice.apply)
  given SchemaFor[Choice] = SchemaFor[Either[String, Int]].forType[Choice]
  case class Choices(id: Int, choice: Choice = Choice(Right(7)), nested: List[Choice] = List(Choice(Right(9))))

  case class Label(@AvroName("color") colour: Colour)
  case class Packed(numbers: Map[String, List[BigDecimal]], labels: List[Label])
  case class Boxes(id: Int, box: Packed = Packed(Map("a" -> List(BigDecimal("-1.25"))), List(Label(Colour.Red))))
  case class Count(id: Int, total: Option[Int] = Some(7))
  case class Total(id: Int, amount: BigDecimal = BigDecimal("12.3456"))
  case class Report(id: Int, counts: List[Count] = List(Count(2)), note: Option[String] = Some("hello"),
                    choice: Option[Either[String, Int]] = Some(Right(4)))
}

class EncodedDefaultTest extends AnyFunSuite with Matchers {
  import EncodedDefaultTest.{given, *}

  // Let Avro parse the exported schema and supply each missing field. That
  // catches defaults that look valid until the reader selects a union branch.
  private def read[T: Decoder](schema: Schema): T = {
    val reader = new Schema.Parser().parse(schema.toString)
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val data = DecoderFactory.get().binaryDecoder(Array[Byte](2), null)
    val record = new GenericDatumReader[GenericRecord](writer, reader).read(null, data)
    Decoder[T].strict.decode(reader)(record)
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

  test("forType uses the wrapper's contramap for scalar and nested defaults") {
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
    val stable = original.withNullFirst.schema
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
