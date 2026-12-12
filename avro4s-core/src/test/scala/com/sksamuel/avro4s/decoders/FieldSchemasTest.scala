package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.Avro4sConfigurationException
import org.apache.avro.{LogicalType, LogicalTypes, Schema}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/** The schemas that Avro resolves, but with values that then mean something else. */
class FieldSchemasTest extends AnyFunSuite with Matchers {

  private def int = Schema.create(Schema.Type.INT)
  private def long = Schema.create(Schema.Type.LONG)
  private def text = Schema.create(Schema.Type.STRING)
  private val millis = LogicalTypes.timeMillis().addToSchema(int)
  private val micros = LogicalTypes.timeMicros().addToSchema(long)

  private def record(name: String, fields: Schema.Field*) = Schema.createRecord(name, null, null, false, java.util.List.of(fields*))
  private def field(name: String, schema: Schema, aliases: String*) = {
    val field = new Schema.Field(name, schema)
    aliases.foreach(field.addAlias)
    field
  }

  private def misread(writer: Schema, reader: Schema) = FieldSchemas.misread(writer, reader)

  test("another unit is found, wherever it is") {
    val shapes: Seq[Schema => Schema] = Seq(
      identity,
      Schema.createArray(_),
      Schema.createMap(_),
      time => record("R", field("id", int), field("time", time)),
      time => Schema.createArray(record("R", field("time", time))),
      time => Schema.createMap(record("R", field("time", time))),
      time => record("Outer", field("inner", record("R", field("times", Schema.createArray(time))))),
      time => Schema.createUnion(text, time),
      time => Schema.createUnion(Schema.create(Schema.Type.NULL), record("R", field("time", time))),
      time => Schema.createUnion(text, record("R", field("time", time)), record("S", field("time", time))))
    for (shape <- shapes) withClue(s"${shape(millis)}: ") {
      misread(shape(millis), shape(micros)) shouldBe Some((millis, micros))
      // The same unit, and no unit.
      misread(shape(millis), shape(millis)) shouldBe None
      misread(shape(int), shape(micros)) shouldBe None
      misread(shape(millis), shape(long)) shouldBe None
    }
  }

  test("a union on one side only") {
    misread(Schema.createUnion(text, millis), micros) shouldBe Some((millis, micros))
    misread(millis, Schema.createUnion(text, micros)) shouldBe Some((millis, micros))
    // Avro takes the branch of the same type, and does not look at its unit.
    misread(millis, Schema.createUnion(micros, millis)) shouldBe None
    misread(Schema.createUnion(text, micros), micros) shouldBe None
  }

  test("a field that the reader finds by its alias") {
    val writer = record("R", field("old", millis))
    misread(writer, record("R", field("time", micros, "old"))) shouldBe Some((millis, micros))
    misread(record("Old", field("time", millis)), {
      val reader = record("New", field("time", micros))
      reader.addAlias("Old")
      reader
    }) shouldBe Some((millis, micros))
  }

  test("a field that is not read") {
    misread(record("R", field("id", int), field("time", millis)), record("R", field("id", int))) shouldBe None
    // Records that cannot be read at all give an error later, and a better one.
    misread(record("R", field("time", millis)), record("R", field("time", micros), field("required", int))) shouldBe None
    misread(record("R", field("time", millis)), record("R", field("time", text))) shouldBe None
    // A long is never read as a date, so only the int is, and that is fine.
    misread(Schema.createUnion(micros, int), LogicalTypes.date().addToSchema(int)) shouldBe None
  }

  test("the path follows original writer names through skips, aliases, unions and containers") {
    val line = record("Line", field("createdAt", millis), field("shippedAt", millis))
    val changed = record("Line", field("sent", micros, "shippedAt"), field("createdAt", millis))
    def lines(item: Schema) =
      Schema.createArray(Schema.createMap(Schema.createUnion(Schema.create(Schema.Type.NULL), item)))
    val writer = record("Envelope", field("unused", int), field("order", record("Order", field("lines", lines(line)))))
    val reader = record("Envelope", field("purchase", record("Order", field("items", lines(changed), "lines")), "order"))
    val error = intercept[Avro4sConfigurationException](FieldSchemas.requireCompatibleUnits(writer, reader))
    error.getMessage should include("writer field 'order.lines.shippedAt'")
    error.getMessage should include("time-millis")
    error.getMessage should include("time-micros")
  }

  test("a record that holds itself") {
    def list(time: Schema) = {
      val node = Schema.createRecord("Node", null, null, false)
      node.setFields(java.util.List.of(field("next", Schema.createUnion(Schema.create(Schema.Type.NULL), node)), field("time", time)))
      node
    }
    misread(list(millis), list(micros)) shouldBe Some((millis, micros))
    misread(list(millis), list(long)) shouldBe None
  }

  test("decimals") {
    def bytes(unscaled: LogicalType) = unscaled.addToSchema(Schema.create(Schema.Type.BYTES))
    val cents = bytes(LogicalTypes.decimal(8, 2))
    misread(cents, bytes(LogicalTypes.decimal(10, 2))) shouldBe None
    misread(cents, bytes(LogicalTypes.decimal(8, 3))) shouldBe defined
    misread(cents, text) shouldBe defined
    misread(text, cents) shouldBe defined
  }

  test("local and other timestamps") {
    val local = LogicalTypes.localTimestampMillis().addToSchema(long)
    misread(local, LogicalTypes.timestampMillis().addToSchema(long)) shouldBe None
    misread(local, LogicalTypes.timestampMicros().addToSchema(long)) shouldBe defined
  }
}
