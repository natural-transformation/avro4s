package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.generic.{GenericData, GenericRecord, IndexedRecord}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import scala.util.Using

/**
  * Pins the behaviour of sealed trait unions, sealed trait enums, options and eithers.
  * The allocation work in these codecs must not change any of it.
  */
object UnionCodecSafetyTest {
  sealed trait Shape
  case class Circle(radius: Int) extends Shape
  case class Square(side: Int) extends Shape
  @AvroName("Tri") case class Triangle(base: Int, height: Int) extends Shape

  sealed trait Colour
  case object Red extends Colour
  @AvroSortPriority(5) case object Green extends Colour
  case object Blue extends Colour

  // A nested sealed trait: Animal has a direct case class and a sealed sub-trait.
  sealed trait Animal
  case class Dog(name: String) extends Animal
  sealed trait Bird extends Animal
  case class Parrot(words: Int) extends Bird
  case class Crow(age: Int) extends Bird

  enum Level {
    case Low, Mid, High
  }

  case class Holder(shape: Shape, colour: Colour, level: Level, maybe: Option[Shape], either: Either[String, Circle])

  val shapeSchema: Schema = AvroSchema[Shape]
  lazy val shapeEncoder: Encoder[Shape] = Encoder[Shape]
  lazy val shapeDecoder: Decoder[Shape] = Decoder[Shape]

  val colourSchema: Schema = AvroSchema[Colour]
  lazy val colourEncoder: Encoder[Colour] = Encoder[Colour]
  lazy val colourDecoder: Decoder[Colour] = Decoder[Colour]

  def roundTrip[A](value: A): A = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray))) {
      _.readObject().asInstanceOf[A]
    }
  }

  /** A fresh enum schema object that is equal to, but not the same object as, the given one. */
  def copyOf(schema: Schema): Schema = new Schema.Parser().parse(schema.toString)
}

class UnionCodecSafetyTest extends AnyFunSuite with Matchers {
  import UnionCodecSafetyTest.*

  private def subschema(name: String): Schema =
    shapeSchema.getTypes.stream().filter(_.getName == name).findFirst().get()

  test("union encoder picks the subtype schema for every value") {
    val encode = shapeEncoder.encode(shapeSchema)
    encode(Circle(1)) shouldBe ImmutableRecord(subschema("Circle"), Vector(Integer.valueOf(1)))
    encode(Square(2)) shouldBe ImmutableRecord(subschema("Square"), Vector(Integer.valueOf(2)))
    encode(Triangle(3, 4)) shouldBe ImmutableRecord(subschema("Tri"), Vector(Integer.valueOf(3), Integer.valueOf(4)))
    // the same prepared function again, in another order
    encode(Square(5)) shouldBe ImmutableRecord(subschema("Square"), Vector(Integer.valueOf(5)))
  }

  test("union encoder rejects a value that is no subtype with the Magnolia message") {
    val encode = shapeEncoder.encode(shapeSchema)
    val error = intercept[IllegalArgumentException](encode(null.asInstanceOf[Shape]))
    error.getMessage should startWith("The given value `null` is not a sub type of `")
    error.getMessage should include("Shape")
  }

  test("union decoder finds the subtype by the record's full schema name") {
    val decode = shapeDecoder.decode(shapeSchema)
    val encode = shapeEncoder.encode(shapeSchema)
    List(Circle(1), Square(2), Triangle(3, 4), Circle(5)).foreach { shape =>
      decode(encode(shape)) shouldBe shape
    }
  }

  test("union decoder accepts records from another writer schema with the same name") {
    val decode = shapeDecoder.decode(shapeSchema)
    val other = copyOf(subschema("Square"))
    val record = new GenericData.Record(other)
    record.put("side", 7)
    decode(record) shouldBe Square(7)
  }

  test("union decoder reports an unknown schema name with the sorted names") {
    val decode = shapeDecoder.decode(shapeSchema)
    val unknown = org.apache.avro.SchemaBuilder.record("Unknown").namespace("x").fields().requiredInt("a").endRecord()
    val record = new GenericData.Record(unknown)
    record.put("a", 1)
    val error = intercept[Avro4sDecodingException](decode(record))
    error.getMessage shouldBe
      "Could not find schema x.Unknown in type union schemas " +
        "[com.sksamuel.avro4s.codecs.UnionCodecSafetyTest.Circle, " +
        "com.sksamuel.avro4s.codecs.UnionCodecSafetyTest.Square, " +
        "com.sksamuel.avro4s.codecs.UnionCodecSafetyTest.Tri]"
  }

  test("union decoder rejects a value that is not a GenericContainer") {
    val decode = shapeDecoder.decode(shapeSchema)
    val error = intercept[Avro4sDecodingException](decode("not a record"))
    error.getMessage shouldBe "Unsupported type not a record in type union decoder"
  }

  test("nested sealed traits round trip through the flattened union") {
    val schema = AvroSchema[Animal]
    val encode = Encoder[Animal].encode(schema)
    val decode = Decoder[Animal].decode(schema)
    List(Dog("rex"), Parrot(3), Crow(9)).foreach { animal =>
      val encoded = encode(animal).asInstanceOf[IndexedRecord]
      encoded.getSchema.getName shouldBe animal.getClass.getSimpleName
      decode(encoded) shouldBe animal
    }
  }

  test("enum encoder returns the symbol of each subtype, following the sort priority") {
    val encode = colourEncoder.encode(colourSchema)
    colourSchema.getEnumSymbols.get(0) shouldBe "Green"
    List(Red, Green, Blue).foreach { colour =>
      val symbol = encode(colour).asInstanceOf[GenericData.EnumSymbol]
      symbol.toString shouldBe colour.toString
      symbol.getSchema shouldBe theSameInstanceAs(colourSchema)
    }
  }

  test("enum encoder rejects a value that is no subtype with the Magnolia message") {
    val encode = colourEncoder.encode(colourSchema)
    val error = intercept[IllegalArgumentException](encode(null.asInstanceOf[Colour]))
    error.getMessage should startWith("The given value `null` is not a sub type of `")
  }

  test("enum decoder decodes symbols of the prepared schema and of an equal copy") {
    val decode = colourDecoder.decode(colourSchema)
    val copy = copyOf(colourSchema)
    List(Red, Green, Blue, Red).foreach { colour =>
      decode(new GenericData.EnumSymbol(colourSchema, colour.toString)) shouldBe theSameInstanceAs(colour)
      decode(new GenericData.EnumSymbol(copy, colour.toString)) shouldBe theSameInstanceAs(colour)
    }
  }

  test("enum decoder keeps its errors for unknown symbols and other inputs") {
    val decode = colourDecoder.decode(colourSchema)
    val unknown = intercept[NoSuchElementException](decode(new GenericData.EnumSymbol(colourSchema, "Purple")))
    unknown.getMessage shouldBe "key not found: Purple"
    intercept[MatchError](decode("Red"))
  }

  test("Scala 3 enum codecs round trip every case") {
    val schema = AvroSchema[Level]
    val encode = Encoder[Level].encode(schema)
    val decode = Decoder[Level].decode(schema)
    Level.values.foreach { level =>
      val encoded = encode(level)
      encoded.toString shouldBe level.toString
      decode(encoded) shouldBe theSameInstanceAs(level)
    }
  }

  test("enum decoder gives a custom subtype decoder the value's own schema") {
    val seen = new java.util.concurrent.ConcurrentLinkedQueue[Schema]()
    given Decoder[Red.type] = new Decoder[Red.type] {
      def decode(schema: Schema): Any => Red.type = {
        seen.add(schema)
        _ => Red
      }
    }
    val decode = Decoder[Colour].decode(colourSchema)
    val copy = copyOf(colourSchema)
    decode(new GenericData.EnumSymbol(colourSchema, "Red")) shouldBe Red
    decode(new GenericData.EnumSymbol(copy, "Red")) shouldBe Red
    decode(new GenericData.EnumSymbol(colourSchema, "Blue")) shouldBe Blue
    // Every schema the custom decoder was prepared with is one of the two enum schemas,
    // and the copy was passed when the value carried the copy.
    seen.stream().allMatch(s => (s eq colourSchema) || (s eq copy)) shouldBe true
    seen.stream().anyMatch(s => s eq copy) shouldBe true
  }

  test("enum decoder runs a custom subtype decoder's function for every value") {
    val applied = new java.util.concurrent.atomic.AtomicInteger()
    given Decoder[Blue.type] = new Decoder[Blue.type] {
      def decode(schema: Schema): Any => Blue.type = _ => { applied.incrementAndGet(); Blue }
    }
    val decode = Decoder[Colour].decode(colourSchema)
    applied.get shouldBe 0
    decode(new GenericData.EnumSymbol(colourSchema, "Blue")) shouldBe Blue
    decode(new GenericData.EnumSymbol(copyOf(colourSchema), "Blue")) shouldBe Blue
    decode(new GenericData.EnumSymbol(colourSchema, "Red")) shouldBe Red
    applied.get shouldBe 2
  }

  test("a failing custom subtype decoder fails when a value is decoded, not when preparing") {
    given Decoder[Red.type] = new Decoder[Red.type] {
      def decode(schema: Schema): Any => Red.type = throw new IllegalStateException("cannot prepare Red")
    }
    val decode = Decoder[Colour].decode(colourSchema)
    decode(new GenericData.EnumSymbol(colourSchema, "Blue")) shouldBe Blue
    val error = intercept[IllegalStateException](decode(new GenericData.EnumSymbol(colourSchema, "Red")))
    error.getMessage shouldBe "cannot prepare Red"
  }

  test("prepared union functions survive Java serialization") {
    val encodeShape = roundTrip(shapeEncoder.encode(shapeSchema))
    val decodeShape = roundTrip(shapeDecoder.decode(shapeSchema))
    decodeShape(encodeShape(Triangle(1, 2))) shouldBe Triangle(1, 2)
    // Prepared enum functions hold GenericData.EnumSymbol values, which Avro does not
    // make Serializable. That was already so before this change, so it is not pinned here.
  }

  test("a union prepares the encoder of each case once") {
    var prepared = 0
    given Encoder[Circle] = new Encoder[Circle] {
      override def encode(schema: Schema): Circle => AnyRef = { prepared += 1; _ => "circle" }
    }
    val encode = Encoder.derived[Shape].encode(shapeSchema)
    prepared shouldBe 1
    for (radius <- 1 to 5) encode(Circle(radius)) shouldBe "circle"
    prepared shouldBe 1
  }

  test("a record with union, enum, option and either fields round trips through Avro binary") {
    val values = List(
      Holder(Circle(1), Red, Level.High, Some(Square(2)), Right(Circle(3))),
      Holder(Triangle(5, 6), Blue, Level.Low, None, Left("left"))
    )
    val schema = AvroSchema[Holder]
    val bytes = new ByteArrayOutputStream()
    val out = AvroOutputStream.binary[Holder].to(bytes).build()
    values.foreach(out.write)
    out.close()
    val in = AvroInputStream.binary[Holder].from(bytes.toByteArray).build(schema, schema)
    in.iterator.toList shouldBe values
    in.close()
  }

  test("option and either decoders keep their results and errors") {
    val optionDecode = Decoder[Option[String]].decode(AvroSchema[Option[String]])
    optionDecode(null) shouldBe None
    optionDecode(new Utf8("a")) shouldBe Some("a")

    val eitherSchema = AvroSchema[Either[String, Int]]
    val eitherDecode = Decoder[Either[String, Int]].decode(eitherSchema)
    eitherDecode(new Utf8("a")) shouldBe Left("a")
    eitherDecode(Integer.valueOf(3)) shouldBe Right(3)
    val error = intercept[Avro4sDecodingException](eitherDecode(java.lang.Boolean.TRUE))
    error.getMessage shouldBe "Could not decode true into Either[string, int]"
  }
}
