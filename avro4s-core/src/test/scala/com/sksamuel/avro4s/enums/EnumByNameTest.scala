package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.apache.avro.specific.SpecificData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream

object EnumByNameTest {
  enum Speed { case Slow, Fast }
  object Speed {
    given Codec[Speed] = EnumCodec(EnumMapping.ByName)
  }
  case class Car(speed: Speed)
  case class DefaultCar(speed: Speed = Speed.Slow)
  case class Cars(main: Option[Speed], others: List[Speed], named: Map[String, Speed])
  case class DefaultCars(main: Option[Speed] = None, others: List[Speed] = Nil)

  // The name of the first one is a word of Java.
  enum Tempo { @AvroName("default") case Normal; case Fast, Slow }
  object Tempo {
    given Codec[Tempo] = EnumCodec(EnumMapping.ByName)
  }
  case class Song(speed: Tempo)
  case class DefaultSong(speed: Tempo = Tempo.Slow)

  enum Volume { case Quiet, Loud }
  object Volume {
    given Codec[Volume] = EnumCodec(EnumMapping.ByName)
  }
  case class Radio(volume: Volume = Volume.Quiet)
  // Enums of Java. Their constants have the names that Avro knows, and other texts.
  enum JavaVolume extends java.lang.Enum[JavaVolume] {
    case Quiet, Loud, Odd
    override def toString: String = s"very $name"
  }
  enum OtherVolume extends java.lang.Enum[OtherVolume] {
    case QUIET, LOUD
    override def toString: String = name.toLowerCase.capitalize
  }

  // A GenericEnumSymbol that is neither a GenericData.EnumSymbol nor an enum of Java.
  final class OwnSymbol(symbol: String) extends org.apache.avro.generic.GenericEnumSymbol[OwnSymbol] {
    override def getSchema: Schema = SchemaBuilder.enumeration("Own").symbols(symbol)
    override def compareTo(other: OwnSymbol): Int = toString.compareTo(other.toString)
    override def toString: String = symbol
  }

  enum Noise extends java.lang.Enum[Noise] { @AvroName("loud") @AvroAlias("Loud") @AvroSortPriority(-1) case Loud; case Soft }

  // A case with the name of its enum, which has no annotation itself.
  enum State { @AvroName("State") case Ready; case Idle }
  // Both have the same annotation.
  @AvroName("Mode") enum Setting { @AvroName("Mode") case On; case Off }
  // The same, with the name in Scala as an alias, for the derived schema.
  enum Phase { @AvroName("Phase") @AvroAlias("Ready") case Ready; case Idle }
  // The same, and another case has the name that the first one has in Scala.
  enum Door { @AvroName("Door") case Open; @AvroName("Open") case Ajar }
  enum Lock { @AvroName("Open") case Ajar; @AvroName("Lock") case Open }
  // The same, but an alias. The derived schema has the symbol Open too, and 5.x means the case Open by it.
  enum Gate { @AvroName("Gate") case Open; @AvroAlias("Open") case Ajar }
  // Here the annotations say the same of two cases.
  enum Lid { @AvroName("Lid") case Open; @AvroName("Lid") case Ajar }
  enum Tap { @AvroName("Tap") case Open; @AvroAlias("Tap") case Ajar }
  val state: Codec[State] = EnumCodec(EnumMapping.ByName)
  val setting: Codec[Setting] = EnumCodec(EnumMapping.ByName)
}

/** Enums by name, with values and schemas that are out of the ordinary. */
class EnumByNameTest extends AnyFunSuite with Matchers {
  import EnumByNameTest.*

  private def symbol(schema: Schema, name: String) = new GenericData.EnumSymbol(schema, name)
  private def nullable(schema: Schema) = Schema.createUnion(Schema.create(Schema.Type.NULL), schema)

  private def recordSchema(fields: (String, Schema)*): Schema =
    fields.foldLeft(SchemaBuilder.record("Written").fields()) { case (builder, (field, schema)) =>
      builder.name(field).`type`(schema).noDefault()
    }.endRecord()

  private def record(schema: Schema, values: (String, Any)*): GenericData.Record = {
    val record = new GenericData.Record(schema)
    values.foreach((name, value) => record.put(name, value))
    record
  }

  // ---- the enums of specific records ----

  private val pace = Pace.SCHEMA$

  test("an enum of Java that Avro generated is a symbol too") {
    Decoder[Speed].decode(pace)(Pace.Fast) shouldBe Speed.Fast
    Decoder[Speed].decode(pace)(Pace.Slow) shouldBe Speed.Slow
  }

  test("an enum of Java without a schema is a symbol too, by the name of the constant and not by its text") {
    Decoder[Volume].decode(pace)(JavaVolume.Loud) shouldBe Volume.Loud
    val schema = recordSchema("volume" -> pace)
    def read(value: Any) = FromRecord[Radio](schema).from(record(schema, "volume" -> value))
    read(JavaVolume.Loud) shouldBe Radio(Volume.Loud)
    // A constant without a case. Others have one, so the field has its default.
    intercept[Avro4sDecodingException](Decoder[Volume].decode(pace)(JavaVolume.Odd)).getMessage should include("the symbol Odd")
    read(JavaVolume.Odd) shouldBe Radio(Volume.Quiet)
    // None of the constants has one.
    for (value <- Seq[Any](OtherVolume.LOUD, java.time.DayOfWeek.MONDAY)) intercept[Avro4sConfigurationException](read(value))
  }

  test("an enum of Java in a record") {
    val schema = recordSchema("speed" -> pace)
    val written = record(schema, "speed" -> Pace.Fast)
    FromRecord[Car](schema).from(written) shouldBe Car(Speed.Fast)
    // Not its default, Slow.
    FromRecord[DefaultCar](schema).from(written) shouldBe DefaultCar(Speed.Fast)
    FromRecord[DefaultCar](AvroSchema[DefaultCar]).from(written) shouldBe DefaultCar(Speed.Fast)
  }

  test("a symbol that is a word of Java, and enums of Java in all forms that Avro has") {
    val schema = recordSchema("speed" -> pace)
    for ((name, expected) <- Seq("default" -> Tempo.Normal, "Fast" -> Tempo.Fast, "Slow" -> Tempo.Slow)) {
      for (value <- forms(name)) withClue(s"$value of ${value.getClass}: ") {
        Decoder[Tempo].decode(pace)(value) shouldBe expected
        val written = record(schema, "speed" -> value)
        FromRecord[Song](schema).from(written) shouldBe Song(expected)
        // Not its default, Slow.
        FromRecord[DefaultSong](schema).from(written) shouldBe DefaultSong(expected)
      }
    }
    // Only such a symbol has two names.
    intercept[Avro4sDecodingException](Decoder[Tempo].decode(pace)(symbol(pace, "Fast$")))
  }

  /** A symbol in each form that Avro has. */
  private def forms(name: String): Seq[AnyRef] = {
    val constant = Pace.valueOf(SpecificData.mangle(name))
    // The last one is what Avro makes of the constant when it copies a specific record to a generic one.
    Seq(symbol(pace, name), constant, OldPace.valueOf(constant.name), GenericData.get.deepCopy(pace, constant))
  }

  test("an enum of Java that does not fit is an error in all its forms, also with a decoder for another schema") {
    val schema = recordSchema("volume" -> pace)
    // It has the same name, and symbols that fit.
    val other = recordSchema("volume" -> SchemaBuilder.enumeration("Pace").namespace(pace.getNamespace).symbols("Quiet", "Loud"))
    for (prepared <- Seq(schema, other)) {
      val from = FromRecord[Radio](prepared)
      for (name <- Seq("Fast", "default"); value <- forms(name)) withClue(s"$value of ${value.getClass}: ")(
        // Not its default, Quiet.
        intercept[Avro4sConfigurationException](from.from(record(schema, "volume" -> value))).getMessage should include("[Fast, Slow, default"))
    }
  }

  test("a symbol of a class of its own") {
    Decoder[Speed].decode(pace)(new OwnSymbol("Fast")) shouldBe Speed.Fast
    intercept[Avro4sConfigurationException](Decoder[Speed].decode(pace)(new OwnSymbol("Warp")))
  }

  // ---- schemas without any symbol of the cases ----

  private val other = SchemaBuilder.enumeration("Speed").symbols("Warp", "Jump")
  private val cars = recordSchema("main" -> nullable(other), "others" -> Schema.createArray(other), "named" -> Schema.createMap(other))
  private val noCars = Cars(None, Nil, Map.empty)

  test("an enum that does not fit the schema is no problem when there is no value of it") {
    Encoder[Option[Speed]].encode(nullable(other))(None) shouldBe null
    Decoder[Option[Speed]].decode(nullable(other))(null) shouldBe None
    val written = Encoder[Cars].encode(cars)(noCars)
    Decoder[Cars].decode(cars)(written) shouldBe noCars
    // In a stream too, where the schemas are the same.
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Cars](cars, Encoder[Cars]).to(out).build()
    stream.write(noCars)
    stream.close()
    AvroInputStream.binary[Cars].from(out.toByteArray).build(cars, cars).iterator.toList shouldBe List(noCars)
  }

  test("an enum that does not fit the schema is an error when there is a value of it") {
    intercept[Avro4sEncodingException](Encoder[Option[Speed]].encode(nullable(other))(Some(Speed.Fast))).getMessage should include("Fast")
    intercept[Avro4sConfigurationException](Decoder[Option[Speed]].decode(nullable(other))(symbol(other, "Warp"))).getMessage should include("Warp")
    for (bad <- Seq(noCars.copy(main = Some(Speed.Fast)), noCars.copy(others = List(Speed.Fast)), noCars.copy(named = Map("a" -> Speed.Fast))))
      intercept[Avro4sEncodingException](Encoder[Cars].encode(cars)(bad))
    for (values <- Seq("main" -> symbol(other, "Jump"), "others" -> java.util.List.of(symbol(other, "Jump")), "named" -> java.util.Map.of("a", symbol(other, "Jump")))) {
      val written = record(cars, "others" -> java.util.List.of(), "named" -> java.util.Map.of())
      written.put(values._1, values._2)
      intercept[Avro4sConfigurationException](Decoder[Cars].decode(cars)(written))
    }
  }

  test("an enum that does not fit the schema is an error in a field with a default too") {
    val schema = recordSchema("speed" -> other)
    val written = record(schema, "speed" -> symbol(other, "Warp"))
    intercept[Avro4sConfigurationException](Decoder[DefaultCar].decode(schema)(written))
    // Also when the decoder was prepared with another schema.
    intercept[Avro4sConfigurationException](FromRecord[DefaultCar](AvroSchema[DefaultCar]).from(written))
    val many = recordSchema("main" -> nullable(other), "others" -> Schema.createArray(other))
    for (values <- Seq(Seq("main" -> symbol(other, "Warp"), "others" -> java.util.List.of()), Seq("others" -> java.util.List.of(symbol(other, "Warp")))))
      intercept[Avro4sConfigurationException](Decoder[DefaultCars].decode(many)(record(many, values*)))
    Decoder[DefaultCars].decode(many)(record(many, "others" -> java.util.List.of())) shouldBe DefaultCars()
  }

  test("an enum that extends java.lang.Enum, with the names in Scala as aliases") {
    // As in all versions 5.x, the derived schema ignores the annotations.
    val schema = AvroSchema[Noise]
    schema.getEnumSymbols shouldBe java.util.List.of("Loud", "Soft")
    val codec: Codec[Noise] = EnumCodec(EnumMapping.ByName)
    for (value <- Noise.values) codec.decode(schema)(codec.encode(schema)(value)) shouldBe value
    codec.encode(schema)(Noise.Loud) shouldBe symbol(schema, "Loud")
  }

  // ---- a case with the name of its enum ----

  test("a case can have the name of its enum") {
    val states = SchemaBuilder.enumeration("State").symbols("State", "Idle")
    state.encode(states)(State.Ready) shouldBe symbol(states, "State")
    state.decode(states)(symbol(states, "State")) shouldBe State.Ready
    val settings = SchemaBuilder.enumeration("Mode").symbols("Off", "Mode")
    setting.encode(settings)(Setting.On) shouldBe symbol(settings, "Mode")
    setting.decode(settings)(symbol(settings, "Mode")) shouldBe Setting.On
  }

  test("a case with the name of its enum leaves its own name to another case that asks for it") {
    def check[T](codec: Codec[T], enumName: String)(open: T, ajar: T): Unit =
      for (symbols <- Seq(enumName, "Open").permutations) withClue(s"$symbols: ") {
        val schema = SchemaBuilder.enumeration(enumName).symbols(symbols*)
        for ((value, name) <- Seq(open -> enumName, ajar -> "Open")) {
          codec.encode(schema)(value) shouldBe symbol(schema, name)
          codec.decode(schema)(symbol(schema, name)) shouldBe value
        }
      }
    check(EnumCodec[Door](EnumMapping.ByName), "Door")(Door.Open, Door.Ajar)
    check(EnumCodec[Lock](EnumMapping.ByName), "Lock")(Lock.Open, Lock.Ajar)
  }

  test("two cases cannot both have the same name or alias, also when it is the name of their enum") {
    def rejects[T](codec: Codec[T], schema: Schema, name: String): Unit =
      for (prepare <- Seq(() => codec.encode(schema), () => codec.decode(schema)))
        intercept[Avro4sConfigurationException](prepare()).getMessage should endWith(s" has the name or the alias $name")
    rejects(EnumCodec[Lid](EnumMapping.ByName), SchemaBuilder.enumeration("Lid").symbols("Lid", "Open", "Ajar"), "Lid")
    rejects(EnumCodec[Tap](EnumMapping.ByName), SchemaBuilder.enumeration("Tap").symbols("Tap", "Open", "Ajar"), "Tap")
  }

  test("the derived schema ignores the name of a case that is the name of its enum, as in all versions 5.x") {
    val states = AvroSchema[State]
    states.getEnumSymbols shouldBe java.util.List.of("Ready", "Idle")
    AvroSchema[Setting].getEnumSymbols shouldBe java.util.List.of("On", "Off")
    // So the case has no symbol there, and it says what to do.
    intercept[Avro4sEncodingException](state.encode(states)(State.Ready)).getMessage should (include("no symbol State") and include("@AvroAlias"))
    state.encode(states)(State.Idle) shouldBe symbol(states, "Idle")
    // With the name in Scala as an alias, the derived schema fits.
    val phase: Codec[Phase] = EnumCodec(EnumMapping.ByName)
    val phases = AvroSchema[Phase]
    phases.getEnumSymbols shouldBe java.util.List.of("Ready", "Idle")
    for (value <- Phase.values) phase.decode(phases)(phase.encode(phases)(value)) shouldBe value
    // An alias says what a symbol means, also one that the derived schema has for another case.
    val gate: Codec[Gate] = EnumCodec(EnumMapping.ByName)
    AvroSchema[Gate].getEnumSymbols shouldBe java.util.List.of("Open", "Ajar")
    gate.decode(AvroSchema[Gate])(symbol(AvroSchema[Gate], "Open")) shouldBe Gate.Ajar
  }
}
