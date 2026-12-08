package com.sksamuel.avro4s.record

import com.sksamuel.avro4s.{AvroInputStream, AvroOutputStream, AvroSchema, Decoder, Encoder, SchemaFor}
import org.apache.avro.Schema
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.apache.avro.io.EncoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.time.Instant
import scala.jdk.CollectionConverters.*

/**
  * Before the fix, the Tuple6 schema reused the fifth element's schema for `_6`. Each test below
  * covers one way that showed up, using a pair of `_5` / `_6` types that differ.
  */
class Tuple6RoundTrip extends AnyFunSuite with Matchers {

  case class Test6(z: (String, Int, Boolean, Double, Long, Float))

  private def binaryRoundTrip[T: SchemaFor: Encoder: Decoder](value: T): List[T] = {
    val schema = SchemaFor[T].schema
    val bytes = new ByteArrayOutputStream()
    val output = AvroOutputStream.binary[T].to(bytes).build()
    output.write(value)
    output.close()
    val input = AvroInputStream.binary[T].from(bytes.toByteArray).build(schema, schema)
    try input.iterator.toList
    finally input.close()
  }

  private def sixth[T: SchemaFor]: Schema = SchemaFor[T].schema.getField("_6").schema()

  test("tuple6 binary round trip with six distinct element types") {
    val value = Test6(("hello", 42, true, 12.34, 9876543210L, 1.5f))
    binaryRoundTrip(value) shouldBe List(value)
  }

  // Previously _6 was "int": the long was silently truncated on write (5000000000 read back as 705032704).
  test("tuple6 (Int, Long) keeps a long that does not fit in an int") {
    val value = ("a", 1, true, 2.0, 7, 5000000000L)
    sixth[(String, Int, Boolean, Double, Int, Long)].getType shouldBe Schema.Type.LONG
    binaryRoundTrip(value) shouldBe List(value)
  }

  // Previously _6 was ["null","int"]: writing and reading worked, but the schema shape was wrong.
  test("tuple6 (Option[Int], Int) gives _6 a plain int schema") {
    val value = ("a", 1, true, 2.0, Option(3), 4)
    sixth[(String, Int, Boolean, Double, Option[Int], Int)].getType shouldBe Schema.Type.INT
    binaryRoundTrip(value) shouldBe List(value)
  }

  test("tuple6 (Option[Int], Int) binary from the old schema reads back with the old writer schema") {
    type T = (String, Int, Boolean, Double, Option[Int], Int)
    val newSchema = AvroSchema[T]
    val oldTupleFields = newSchema.getFields.asScala.map { f =>
      val s = if (f.name == "_6") newSchema.getField("_5").schema() else f.schema()
      new Schema.Field(f.name, s)
    }
    val oldSchema = Schema.createRecord("Tuple6", null, "scala", false, oldTupleFields.asJava)

    val record = new GenericData.Record(oldSchema)
    record.put("_1", "a")
    record.put("_2", 1)
    record.put("_3", true)
    record.put("_4", 2.0)
    record.put("_5", 3)
    record.put("_6", 4)
    val bytes = new ByteArrayOutputStream()
    val encoder = EncoderFactory.get().binaryEncoder(bytes, null)
    new GenericDatumWriter[GenericData.Record](oldSchema).write(record, encoder)
    encoder.flush()

    val input = AvroInputStream.binary[T].from(bytes.toByteArray).build(oldSchema, newSchema)
    try input.iterator.toList shouldBe List(("a", 1, true, 2.0, Some(3), 4))
    finally input.close()
  }

  // Previously _6 was "float": the write succeeded but the value could not be decoded.
  test("tuple6 (Float, Double) writes and reads back a double") {
    val value = ("a", 1, true, 2.0, 1.5f, 2.25)
    sixth[(String, Int, Boolean, Double, Float, Double)].getType shouldBe Schema.Type.DOUBLE
    binaryRoundTrip(value) shouldBe List(value)
  }

  // Previously _6 was a timestamp-millis long: binary-compatible, but with the wrong logical type.
  test("tuple6 (Instant, Long) gives _6 a plain long schema") {
    val value = ("a", 1, true, 2.0, Instant.ofEpochMilli(1000), 5000000000L)
    val schema = sixth[(String, Int, Boolean, Double, Instant, Long)]
    schema.getType shouldBe Schema.Type.LONG
    schema.getLogicalType shouldBe null
    binaryRoundTrip(value) shouldBe List(value)
  }

  // Previously _6 was "string": writing failed with a ClassCastException.
  test("tuple6 (String, Int) can be written") {
    val value = ("a", 1, true, 2.0, "s", 3)
    sixth[(String, Int, Boolean, Double, String, Int)].getType shouldBe Schema.Type.INT
    binaryRoundTrip(value) shouldBe List(value)
  }
}
