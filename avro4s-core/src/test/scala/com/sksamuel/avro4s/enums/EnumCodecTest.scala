package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import scala.reflect.ClassTag

object EnumCodecTest {

  // Types with their codec in the companion object.
  sealed trait Speed
  case object Slow extends Speed
  case object Fast extends Speed
  object Speed {
    given Codec[Speed] = EnumCodec(EnumMapping.ByName)
  }

  enum Gear { case First, Second, Third }
  object Gear {
    given Codec[Gear] = EnumCodec(EnumMapping.ByName)
  }

  case class Engine(speed: Speed, gear: Gear)
  case class Car(engine: Engine, spare: Option[Engine], speeds: List[Speed], gears: Map[String, Gear], limit: Either[Int, Gear])
  object Car {
    given TypeGuardedDecoding[Gear] = new TypeGuardedDecoding[Gear] {
      override def guard(schema: Schema): PartialFunction[Any, Boolean] = { case _: GenericData.EnumSymbol => true }
    }
  }
  case class Bike(speed: Speed = Slow)

  // Read in one way and written in the other, to convert old files.
  enum Letter { case A, B }
  object Letter {
    given Decoder[Letter] = EnumCodec(EnumMapping.LegacyPositional)
    given Encoder[Letter] = EnumCodec(EnumMapping.ByName)
  }
  case class Word(letters: List[Letter])

  // Types without one.
  enum Level {
    case Low
    @AvroAlias("Top") @AvroAlias("Peak") case High
  }
  sealed trait Status
  @AvroAlias("Waiting") case object Pending extends Status
  @AvroAlias("Canceled") case object Cancelled extends Status

  @AvroName("Direction") @AvroAlias("Course")
  enum Way { case Up, Down }

  // The trait and one of its cases had the same name before.
  @AvroAlias("Former") sealed trait Renamed
  @AvroAlias("Former") case object Current extends Renamed
  case object Other extends Renamed

  @AvroName("Tone") enum Sound { @AvroName("loud") case Noise; @AvroAlias("Silence") case Silence }

  enum Figure {
    case Dot
    case Disc(radius: Int)
  }

  // The order of the symbols in the derived schema is Cat, Wolf, Dog, Bear.
  sealed trait Animal
  case object Wolf extends Animal
  sealed trait Pet extends Animal
  case object Cat extends Pet
  case object Dog extends Pet
  case object Bear extends Animal

  // Cases that a symbol cannot tell from each other.
  sealed trait Twin
  object One { case object Same extends Twin }
  object Two { case object Same extends Twin }
  sealed trait Rename
  @AvroAlias("Old") case object New extends Rename
  case object Old extends Rename
  sealed trait Heirs
  @AvroAlias("Parent") case object Son extends Heirs
  @AvroAlias("Parent") case object Daughter extends Heirs

  // Not an enum.
  sealed trait Shape
  case class Circle(radius: Int) extends Shape
  case object Point extends Shape

  // Its objects are equal to each other.
  sealed trait Same { override def equals(other: Any): Boolean = other.isInstanceOf[Same]; override def hashCode: Int = 0 }
  case object First extends Same
  case object Second extends Same

  // A case class is not an object, also without parameters: each value is one of its own.
  sealed trait Mixed
  case object Plain extends Mixed
  case class Empty() extends Mixed { var touched = false }
  enum Cell { case Dead; case Alive() }

  // Its values have a member that cannot be serialized.
  enum Period {
    case Daily, Monthly
    val format: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ISO_DATE
  }

  val level: Codec[Level] = EnumCodec(EnumMapping.ByName)
  val status: Codec[Status] = EnumCodec(EnumMapping.ByName)
  val sound: EnumCodec[Sound] = EnumCodec(EnumMapping.ByName)
}

/** What the two mappings do with a schema that is not the derived one. EnumFixtureTest does it with whole files. */
class EnumCodecTest extends AnyFunSuite with Matchers {
  import EnumCodecTest.*

  private def enumOf(name: String, symbols: String*): Schema = SchemaBuilder.enumeration(name).symbols(symbols*)

  private def symbol(schema: Schema, name: String) = new GenericData.EnumSymbol(schema, name)

  private def record(name: String)(fields: (String, Schema)*): Schema =
    fields.foldLeft(SchemaBuilder.record(name).fields()) { case (builder, (field, schema)) =>
      builder.name(field).`type`(schema).noDefault()
    }.endRecord()

  // ---- by name ----

  test("by name, the order of the symbols does not matter") {
    for (symbols <- Seq("Low", "High", "Extra").permutations) withClue(s"$symbols: ") {
      val schema = enumOf("Level", symbols*)
      for (value <- Level.values) {
        level.encode(schema)(value) shouldBe symbol(schema, value.toString)
        level.decode(schema)(symbol(schema, value.toString)) shouldBe value
      }
    }
  }

  test("by name, a symbol without a case is an error that names it") {
    val schema = enumOf("Level", "Low", "Middle", "High")
    val error = intercept[Avro4sDecodingException](level.decode(schema)(symbol(schema, "Middle")))
    error.getMessage should (include("Middle") and include("Level") and include("Low, High"))
    error.value shouldBe symbol(schema, "Middle")
  }

  test("by name, a case without a symbol is an error that names it, and the other cases can be written") {
    val schema = enumOf("Level", "Low")
    level.encode(schema)(Level.Low) shouldBe symbol(schema, "Low")
    val error = intercept[Avro4sEncodingException](level.encode(schema)(Level.High))
    error.getMessage should (include("High") and include("[Low]"))
    // The name that the schema needs, and not the one in Scala.
    val tone = enumOf("Tone", "Noise", "Silence")
    intercept[Avro4sEncodingException](sound.encode(tone)(Sound.Noise)).getMessage should include("symbol loud")
  }

  test("by name, the default symbol of a schema does not stand for another symbol or case") {
    val schema = SchemaBuilder.enumeration("Level").defaultSymbol("Low").symbols("Low", "Extra")
    intercept[Avro4sDecodingException](level.decode(schema)(symbol(schema, "Extra")))
    intercept[Avro4sEncodingException](level.encode(schema)(Level.High))
  }

  test("an enum with a case with parameters has no enum codec: a symbol cannot hold them") {
    val errors = compiletime.testing.typeCheckErrors("EnumCodec[Figure](EnumMapping.ByName)") ++
      compiletime.testing.typeCheckErrors("EnumCodec[Figure](EnumMapping.LegacyPositional)")
    errors.map(_.message).filter(_.contains("parameter of type Int")) should have size 2
  }

  test("by name, a value that is not a symbol is an error") {
    val decode = level.decode(enumOf("Level", "Low", "High"))
    intercept[Avro4sDecodingException](decode("Low"))
    intercept[Avro4sDecodingException](decode(null))
  }

  test("by name, a schema that is not an enum is an error") {
    val schema = Schema.create(Schema.Type.STRING)
    intercept[Avro4sConfigurationException](level.encode(schema))
    intercept[Avro4sConfigurationException](level.decode(schema))
  }

  test("by name, a symbol without a case takes the default of its field, as other values that cannot be read") {
    val speeds = enumOf("Speed", "Fast", "Warp")
    val schema = record("Bike")("speed" -> speeds)
    val bikes = Seq("Warp", "Fast").map { name =>
      val record = new GenericData.Record(schema)
      record.put("speed", symbol(speeds, name))
      Decoder[Bike].decode(schema)(record)
    }
    bikes shouldBe Seq(Bike(Slow), Bike(Fast))
  }

  test("by name, a decoder reads a symbol that only another version of its schema has") {
    val older = enumOf("Level", "Low")
    val newer = enumOf("Level", "High", "Low")
    val decode = level.decode(older)
    Seq("High", "Low").map(name => decode(symbol(newer, name))) shouldBe Seq(Level.High, Level.Low)
  }

  test("by name, the names that annotations give") {
    given heat: Codec[Heat] = EnumCodec(EnumMapping.ByName)
    for (schema <- Seq(enumOf("Temperature", "cool", "warm"), enumOf("Temperature", "warm", "cool"))) {
      Seq[Heat](Hot, Cold).map(heat.encode(schema)) shouldBe Seq(symbol(schema, "warm"), symbol(schema, "cool"))
      Seq("warm", "cool").map(name => heat.decode(schema)(symbol(schema, name))) shouldBe Seq(Hot, Cold)
    }
  }

  test("by name, the cases of nested sealed traits") {
    val animal: Codec[Animal] = EnumCodec(EnumMapping.ByName)
    val schema = enumOf("Animal", "Wolf", "Dog", "Bear", "Cat")
    for (value <- Seq[Animal](Cat, Dog, Wolf, Bear)) {
      animal.encode(schema)(value) shouldBe symbol(schema, value.toString)
      animal.decode(schema)(symbol(schema, value.toString)) shouldBe value
    }
  }

  // ---- aliases ----

  test("by name, an alias stands for the case too") {
    val schema = enumOf("Status", "Canceled", "Waiting")
    status.decode(schema)(symbol(schema, "Canceled")) shouldBe Cancelled
    status.decode(schema)(symbol(schema, "Waiting")) shouldBe Pending
    status.encode(schema)(Cancelled) shouldBe symbol(schema, "Canceled")
  }

  test("by name, a case is written with its name if the schema has it, and otherwise with the first alias there") {
    for ((symbols, expected) <- Seq(Seq("Peak", "Top", "High") -> "High", Seq("Peak", "Top") -> "Peak", Seq("Top", "Low", "Peak") -> "Top")) {
      val schema = enumOf("Level", symbols*)
      level.encode(schema)(Level.High) shouldBe symbol(schema, expected)
      // All of them are read.
      symbols.filter(_ != "Low").map(name => level.decode(schema)(symbol(schema, name))).distinct shouldBe Seq(Level.High)
    }
  }

  test("by name, an alias of a Scala 3 enum is not an alias of its cases") {
    val way: Codec[Way] = EnumCodec(EnumMapping.ByName)
    val schema = enumOf("Direction", "Course", "Down", "Up")
    intercept[Avro4sDecodingException](way.decode(schema)(symbol(schema, "Course")))
    way.encode(schema)(Way.Down) shouldBe symbol(schema, "Down")
  }

  test("by name, a case can have the same alias as its trait") {
    val renamed: Codec[Renamed] = EnumCodec(EnumMapping.ByName)
    val schema = enumOf("Renamed", "Former", "Other")
    renamed.decode(schema)(symbol(schema, "Former")) shouldBe Current
    renamed.encode(schema)(Current) shouldBe symbol(schema, "Former")
  }

  test("by name, a symbol that can stand for two cases is an error, whatever the schema") {
    def rejects[T](codec: Codec[T], symbols: String*): Unit = {
      val schema = enumOf("Some", symbols*)
      intercept[Avro4sConfigurationException](codec.encode(schema)).getMessage should include(symbols.head)
      intercept[Avro4sConfigurationException](codec.decode(schema)).getMessage should include(symbols.head)
    }
    rejects(EnumCodec[Twin](EnumMapping.ByName), "Same", "Other")
    rejects(EnumCodec[Rename](EnumMapping.ByName), "Old", "New")
    rejects(EnumCodec[Heirs](EnumMapping.ByName), "Parent", "Son", "Daughter")
    // Also when the schema does not have that symbol.
    intercept[Avro4sConfigurationException](EnumCodec[Heirs](EnumMapping.ByName).decode(enumOf("Some", "Son", "Daughter")))
  }

  // ---- by position ----

  test("by position, the symbols go to the cases in their order, whatever their names") {
    for (codec <- Seq[(Encoder[Level], Decoder[Level])](
      (Encoder[Level], Decoder[Level]),
      (EnumCodec[Level](EnumMapping.LegacyPositional), EnumCodec[Level](EnumMapping.LegacyPositional))))
      for (symbols <- Seq(Seq("Low", "High"), Seq("High", "Low"), Seq("LOW", "HIGH"), Seq("Low", "HIGH"), Seq("Extra", "Low"))) withClue(s"$symbols: ") {
        val schema = enumOf("Level", symbols*)
        val (encoder, decoder) = codec
        Seq(Level.Low, Level.High).map(encoder.encode(schema)) shouldBe symbols.map(symbol(schema, _))
        symbols.map(name => decoder.decode(schema)(symbol(schema, name))) shouldBe Seq(Level.Low, Level.High)
      }
  }

  test("by position, the cases have the order of the derived schema, also in nested sealed traits") {
    // As in the released version 5.3.0.
    AvroSchema[Animal].getEnumSymbols shouldBe java.util.List.of("Cat", "Wolf", "Dog", "Bear")
    val schema = enumOf("Animal", "A", "B", "C", "D")
    val animals = Seq[Animal](Cat, Wolf, Dog, Bear)
    for (codec <- Seq[(Encoder[Animal], Decoder[Animal])]((Encoder[Animal], Decoder[Animal]),
      (EnumCodec[Animal](EnumMapping.LegacyPositional), EnumCodec[Animal](EnumMapping.LegacyPositional)))) {
      animals.map(codec._1.encode(schema)).map(_.toString) shouldBe Seq("A", "B", "C", "D")
      Seq("A", "B", "C", "D").map(name => codec._2.decode(schema)(symbol(schema, name))) shouldBe animals
    }
  }

  test("by position, the errors are those of the released version") {
    val shorter = enumOf("Level", "Low")
    intercept[IndexOutOfBoundsException](Encoder[Level].encode(shorter))
    intercept[IndexOutOfBoundsException](Decoder[Level].decode(shorter))
    val longer = enumOf("Level", "Low", "High", "Extra")
    intercept[NoSuchElementException](Decoder[Level].decode(longer)(symbol(longer, "Extra")))
  }

  test("the names in a schema never change the mapping") {
    // With none of its names, some of them, or all of them in their order.
    for (symbols <- Seq(Seq("LOW", "HIGH"), Seq("Low", "HIGH"), Seq("Low", "High"))) withClue(s"$symbols: ") {
      val schema = enumOf("Level", symbols*)
      Encoder[Level].encode(schema)(Level.High) shouldBe symbol(schema, symbols(1))
      if (symbols.contains("High")) level.encode(schema)(Level.High) shouldBe symbol(schema, "High")
      else intercept[Avro4sException](level.encode(schema)(Level.High))
    }
  }

  // ---- where the codec is ----

  private val speeds = enumOf("Speed", "Fast", "Slow")
  private val gears = enumOf("Gear", "Third", "First", "Second")
  private val engine = record("Engine")("gear" -> gears, "speed" -> speeds)
  private val car = record("Car")(
    "engine" -> engine,
    "spare" -> Schema.createUnion(Schema.create(Schema.Type.NULL), engine),
    "speeds" -> Schema.createArray(speeds),
    "gears" -> Schema.createMap(gears),
    "limit" -> Schema.createUnion(Schema.create(Schema.Type.INT), gears))
  private val aCar = Car(Engine(Fast, Gear.Second), Some(Engine(Slow, Gear.Third)), List(Slow, Fast), Map("top" -> Gear.Third), Right(Gear.First))

  test("a codec in the companion object is used inside records, options, collections and eithers") {
    val written = Encoder[Car].encode(car)(aCar).asInstanceOf[Record]
    val engines = Seq("engine", "spare").map(written.get(_).asInstanceOf[Record])
    engines.map(_.get("speed").toString) shouldBe Seq("Fast", "Slow")
    engines.map(_.get("gear").toString) shouldBe Seq("Second", "Third")
    written.get("speeds").toString shouldBe "[Slow, Fast]"
    written.get("gears").toString shouldBe "{top=Third}"
    written.get("limit").toString shouldBe "First"
    Decoder[Car].decode(car)(written) shouldBe aCar
  }

  test("a codec in the companion object is used by ToRecord and FromRecord") {
    val written = ToRecord[Car](car).to(aCar)
    written.get("limit").toString shouldBe "First"
    FromRecord[Car](car).from(written) shouldBe aCar
  }

  test("a codec where it is used goes before the one in the companion object, for one direction too") {
    given Decoder[Speed] = EnumCodec(EnumMapping.LegacyPositional)
    val schema = record("Engine")("speed" -> speeds, "gear" -> gears)
    val written = Encoder[Engine].encode(schema)(Engine(Fast, Gear.First)).asInstanceOf[Record]
    written.get("speed").toString shouldBe "Fast"
    // The first symbol is read as the first case: Slow.
    Decoder[Engine].decode(schema)(written) shouldBe Engine(Slow, Gear.First)
  }

  test("an encoder and a decoder in the companion object, to convert files") {
    val schema = record("Word")("letters" -> Schema.createArray(enumOf("Letter", "B", "A")))
    val written = Encoder[Word].encode(schema)(Word(List(Letter.A, Letter.B))).asInstanceOf[Record]
    written.get("letters").toString shouldBe "[A, B]"
    // The first symbol, B, is read as the first case.
    Decoder[Word].decode(schema)(written) shouldBe Word(List(Letter.B, Letter.A))
  }

  test("a type that is not an enum has no enum codec") {
    compiletime.testing.typeCheckErrors("EnumCodec[Shape](EnumMapping.ByName)").map(_.message).mkString should include("parameter of type Int")
  }

  test("an enum codec can be serialized before and after use, also when the values of its enum cannot") {
    def copy[T <: AnyRef](value: T): T = {
      val out = new ByteArrayOutputStream()
      new ObjectOutputStream(out).writeObject(value)
      new ObjectInputStream(new ByteArrayInputStream(out.toByteArray)).readObject().asInstanceOf[T]
    }
    val schema = enumOf("Period", "Monthly", "Daily")
    for (mapping <- EnumMapping.values) withClue(s"$mapping: ") {
      val codec = EnumCodec[Period](mapping)
      copy(codec).decode(schema)(symbol(schema, "Daily")) shouldBe (if (mapping == EnumMapping.ByName) Period.Daily else Period.Monthly)
      codec.encode(schema)(Period.Daily)
      codec.decode(schema)(symbol(schema, "Daily"))
      copy(codec).encode(schema)(Period.Daily) shouldBe codec.encode(schema)(Period.Daily)
    }
  }

  test("by position, a symbol of no case is not fixed by an alias, and the error says what is") {
    val positional: Codec[Level] = EnumCodec(EnumMapping.LegacyPositional)
    val other = enumOf("Level", "Top", "Peak")
    val error = intercept[Avro4sConfigurationException](positional.decode(enumOf("Level", "Low", "High"))(symbol(other, "Peak")))
    error.getMessage should (include("schema that the data was written with") and not include ("@AvroAlias"))
    intercept[Avro4sConfigurationException](level.decode(enumOf("Level", "Low", "High"))(symbol(enumOf("Level", "Warp"), "Warp"))).getMessage should include("@AvroAlias")
  }

  test("cases that are equal are still different cases") {
    val schema = enumOf("Same", "First", "Second")
    for (mapping <- EnumMapping.values) withClue(s"$mapping: ") {
      val codec = EnumCodec[Same](mapping)
      Seq[Same](First, Second).map(codec.encode(schema)).map(_.toString) shouldBe Seq("First", "Second")
      Seq("First", "Second").map(name => codec.decode(schema)(symbol(schema, name))).map(_.getClass) shouldBe Seq(First.getClass, Second.getClass)
    }
    Seq[Same](First, Second).map(Encoder[Same].encode(schema)).map(_.toString) shouldBe Seq("First", "Second")
  }

  test("a case class without parameters is no case of an enum, in both mappings") {
    for (mapping <- EnumMapping.values) withClue(s"$mapping: ") {
      val mixed = EnumCodec[Mixed](mapping)
      val schema = enumOf("Mixed", "Plain", "Empty")
      intercept[Avro4sConfigurationException](mixed.decode(schema)).getMessage should include("Empty")
      intercept[Avro4sConfigurationException](mixed.encode(schema)).getMessage should include("Empty")
      val cell = EnumCodec[Cell](mapping)
      intercept[Avro4sConfigurationException](cell.decode(enumOf("Cell", "Dead", "Alive"))).getMessage should include("Alive")
    }
  }

  test("an enum codec, and its decode function, can be serialized") {
    def copy[T <: AnyRef: ClassTag](value: T): T = {
      val out = new ByteArrayOutputStream()
      new ObjectOutputStream(out).writeObject(value)
      new ObjectInputStream(new ByteArrayInputStream(out.toByteArray)).readObject().asInstanceOf[T]
    }
    val schema = enumOf("Level", "High", "Low")
    val before = level.decode(schema)
    for (decode <- Seq(copy(level).decode(schema), copy(before))) decode(symbol(schema, "High")) shouldBe Level.High
    copy(level).encode(schema)(Level.High) shouldBe symbol(schema, "High")
  }
}
