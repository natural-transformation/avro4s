package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic}
import com.sksamuel.avro4s.codecs.DirectEncodeFixtures.{directBytes, genericBytes}
import org.apache.avro.{Schema, SchemaBuilder, SchemaNormalization}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.util.Using

object DerivedEnumSafetyTest {
  enum Shape {
    case Point
    case Disc(radius: Int)
  }
  case class Drawing(shape: Shape = Shape.Disc(2))
  enum OnlyData {
    case Circle(radius: Int)
    case Square(side: Int)
  }
  @AvroUnion enum Geometry {
    case Circle(radius: Int)
    case Square(side: Int)
  }
  @AvroUnion enum Opt[A] {
    case Full(value: A)
    case Pair(left: A, right: Int)
  }
  @AvroUnion enum Icon {
    case Circle(radius: Int)
    case Unknown
  }
  @AvroUnion enum Status {
    case Active, Unknown
  }
  @AvroUnion @AvroNamespace("custom.icons") enum CustomIcon {
    case Square(side: Int)
    case Unknown
  }
  case class Unknown(id: Int)
  case class Figures(id: Int, icon: Icon = Icon.Unknown, status: Option[Status] = Some(Status.Unknown),
                     other: Unknown = Unknown(7))
  enum Planet(val mass: Double) {
    case Earth extends Planet(1.0)
    case Mars extends Planet(0.107)
  }
  enum Shade {
    @AvroName("DARK") case Dark
    case Bright
  }
  case class Palette(id: Int, shade: Shade = Shade.Dark, previous: Option[Shade] = Some(Shade.Dark),
                     next: Option[Shade] = None)

  @AvroEnumDefault("Ready")
  enum State {
    case Empty
    @AvroName("READY") @AvroSortPriority(10) case Ready
  }
  case class Message(id: Int, state: State = State.Ready, previous: Option[State] = Some(State.Ready))
}

class DerivedEnumSafetyTest extends AnyFunSuite with Matchers {
  import DerivedEnumSafetyTest.*

  test("an opt-in union of records carries the fields of every enum case") {
    val schema = AvroSchema[Geometry]
    schema.isUnion shouldBe true
    val shapes = List(Geometry.Circle(9), Geometry.Square(7))
    val bytes = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.data[Geometry].to(bytes).build())(_.write(shapes))
    Using.resource(AvroInputStream.data[Geometry].from(bytes.toByteArray).build)(_.iterator.toList) shouldBe shapes
    val read = Decoder[Geometry].strict.decode(schema)
    val write = Encoder[Geometry].encode(schema)
    shapes.foreach(shape => read(write(shape)) shouldBe shape)
  }

  test("a generic enum's type arguments belong to its case names and keep the declared namespace") {
    val schema = new Schema.Parser().parse(AvroSchema[Opt[Int]].toString)
    val owner = AvroSchema[Unknown].getNamespace
    val encoder = Encoder[Opt[Int]]
    val decoder = Decoder[Opt[Int]].strict
    val rows = List[(Opt[Int], String)](Opt.Full(42) -> "Full__Int", Opt.Pair(-1, 7) -> "Pair__Int")
    rows.foreach { case (row, name) =>
      schema.getIndexNamed(s"$owner.Opt.$name") should not be null
      val bytes = genericBytes(encoder, schema, row)
      directBytes(encoder, schema, row) shouldBe bytes
      generic(decoder, schema, bytes) shouldBe row
      direct(decoder, schema, bytes) shouldBe row
    }
  }

  test("singleton records are scoped to their enum and can supply scalar and optional defaults") {
    val reader = new Schema.Parser().parse(AvroSchema[Figures].toString)
    val namespace = reader.getNamespace
    reader.getField("icon").schema().getTypes.get(0).getFullName shouldBe s"$namespace.Icon.Unknown"
    reader.getField("status").schema().getTypes.get(0).getFullName shouldBe s"$namespace.Status.Unknown"
    reader.getField("other").schema().getFullName shouldBe s"$namespace.Unknown"
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val input = AvroInputStream.binary[Figures](using Decoder[Figures].strict).from(Array[Byte](2)).build(writer, reader)
    Using.resource(input)(_.iterator.toList) shouldBe List(Figures(1))

    val rows = List(Figures(1), Figures(2, Icon.Circle(9), None), Figures(3, Icon.Unknown, Some(Status.Active)))
    val bytes = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.data(reader, Encoder[Figures]).to(bytes).build())(_.write(rows))
    Using.resource(AvroInputStream.data[Figures].from(bytes.toByteArray).build)(_.iterator.toList) shouldBe rows
    val encode = Encoder[Figures].encode(reader)
    val decode = Decoder[Figures].strict.decode(reader)
    rows.map(row => decode(encode(row))) shouldBe rows
  }

  test("an explicit namespace still wins for singleton and parameterized cases") {
    val schema = AvroSchema[CustomIcon]
    schema.getIndexNamed("custom.icons.Unknown") should not be null
    schema.getIndexNamed("custom.icons.Square") should not be null
    val encode = Encoder[CustomIcon].encode(schema)
    val decode = Decoder[CustomIcon].strict.decode(schema)
    decode(encode(CustomIcon.Unknown)) shouldBe CustomIcon.Unknown
  }

  test("a derived symbol cannot silently discard a case argument") {
    val schema = AvroSchema[Shape]
    val encoder = Encoder[Shape]
    val generic = encoder.encode(schema)
    generic(Shape.Point).toString shouldBe "Point"
    intercept[Avro4sEncodingException](generic(Shape.Disc(2)))
  }

  test("a default cannot discard enum case arguments either") {
    intercept[Avro4sEncodingException](AvroSchema[Drawing])
  }

  test("constant arguments to the parent enum do not prevent writing singleton symbols") {
    val schema = AvroSchema[Planet]
    val encode = Encoder[Planet].encode(schema)
    for (planet <- Planet.values) encode(planet).toString shouldBe planet.toString
  }

  test("reject a case with arguments before committing its bytes to a binary stream") {
    val bytes = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Shape].to(bytes).build()
    try {
      intercept[Avro4sEncodingException](stream.write(Shape.Disc(2)))
      stream.write(Shape.Point)
    } finally stream.close()
    bytes.size() shouldBe 1
  }

  test("renamed and reordered symbols supply enum and field defaults in reader schemas") {
    val reader = new Schema.Parser().parse(AvroSchema[Message].toString)
    reader.getField("state").schema().getEnumDefault shouldBe "READY"
    reader.getField("state").defaultVal() shouldBe "READY"
    reader.getField("previous").defaultVal() shouldBe "READY"
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val in = AvroInputStream.binary[Message].from(Array[Byte](2)).build(writer, reader)
    try in.iterator.next() shouldBe Message(1) finally in.close()
  }

  private def fixture(name: String) = getClass.getResourceAsStream(s"/enum-defaults/5.3.0/$name")

  test("correcting renamed field defaults preserves the 5.3.0 fingerprint, union order and wire bytes") {
    val old = Using.resource(fixture("palette.avsc"))(in => new Schema.Parser().parse(in))
    val current = new Schema.Parser().parse(AvroSchema[Palette].toString)
    for (field <- List("shade", "previous")) {
      old.getField(field).defaultVal() shouldBe "Dark"
      current.getField(field).defaultVal() shouldBe "DARK"
    }
    for (field <- List("previous", "next"))
      current.getField(field).schema() shouldBe old.getField(field).schema()
    SchemaNormalization.parsingFingerprint64(current) shouldBe SchemaNormalization.parsingFingerprint64(old)

    val values = List(Palette(1), Palette(2, Shade.Bright, None, Some(Shade.Bright)))
    val bytes = Using.resource(fixture("palette.bin"))(_.readAllBytes())
    val in = AvroInputStream.binary[Palette].from(bytes).build(current, current)
    Using.resource(in)(_.iterator.toList) shouldBe values
    val out = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.binary[Palette].to(out).build())(_.write(values))
    out.toByteArray shouldBe bytes
  }
}
