package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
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

  // A case with the name of its enum, which has no annotation itself.
  enum State { @AvroName("State") case Ready; case Idle }
  // Both have the same annotation.
  @AvroName("Mode") enum Setting { @AvroName("Mode") case On; case Off }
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

  test("an enum of Java in a record") {
    val schema = recordSchema("speed" -> pace)
    val written = record(schema, "speed" -> Pace.Fast)
    FromRecord[Car](schema).from(written) shouldBe Car(Speed.Fast)
    // Not its default, Slow.
    FromRecord[DefaultCar](schema).from(written) shouldBe DefaultCar(Speed.Fast)
    FromRecord[DefaultCar](AvroSchema[DefaultCar]).from(written) shouldBe DefaultCar(Speed.Fast)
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

  // ---- a case with the name of its enum ----

  test("a case can have the name of its enum") {
    val states = SchemaBuilder.enumeration("State").symbols("State", "Idle")
    state.encode(states)(State.Ready) shouldBe symbol(states, "State")
    state.decode(states)(symbol(states, "State")) shouldBe State.Ready
    val settings = SchemaBuilder.enumeration("Mode").symbols("Off", "Mode")
    setting.encode(settings)(Setting.On) shouldBe symbol(settings, "Mode")
    setting.decode(settings)(symbol(settings, "Mode")) shouldBe Setting.On
  }

  test("a case with the name of its enum has its own name in the derived schema, and that fits too") {
    // As in all versions 5.x.
    val states = AvroSchema[State]
    states.getEnumSymbols shouldBe java.util.List.of("Ready", "Idle")
    for (value <- State.values) state.decode(states)(state.encode(states)(value)) shouldBe value
    val settings = AvroSchema[Setting]
    settings.getEnumSymbols shouldBe java.util.List.of("On", "Off")
    for (value <- Setting.values) setting.decode(settings)(setting.encode(settings)(value)) shouldBe value
  }
}
