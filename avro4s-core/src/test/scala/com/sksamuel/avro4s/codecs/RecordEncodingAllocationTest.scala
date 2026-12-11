package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.encoders.IntEncoder
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericDatumWriter, IndexedRecord}
import org.apache.avro.io.EncoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.time.LocalDate
import scala.util.Using

/**
  * Pins the record and primitive encoding behaviour that the allocation work relies on.
  * Every test here also passes on the code before that work, except the one that pins
  * the work itself: primitive encoders return the box they are given.
  */
object RecordEncodingAllocationTest {
  case class Primitives(i: Int, l: Long, d: Double, f: Float, s: Short, b: Byte, z: Boolean)
  case class Small(number: Int, total: Long)
  case class Outer(left: Small, right: Small, label: String)
  case class Renamed(@AvroName("wire") value: Long, other: Int)
  case class Boxed(maybe: Option[Int], many: List[Long], days: LocalDate)
  case class One(a: Int)
  case class Eight(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int)
  case class Nine(a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int, i: Int)
  case class SameName(@AvroName("x") first: Int, @AvroName("x") second: Int)
  case class Traced(first: Int, second: Int, third: Int)

  // Values outside the JVM box caches (-128..127), so these boxes are fresh objects. The
  // Byte and the Boolean are the exception: their boxes always come from a cache.
  val primitives: Primitives = Primitives(100001, 200002L, 3.25, 4.5f, 1001.toShort, 99.toByte, true)
}

class RecordEncodingAllocationTest extends AnyFunSuite with Matchers {
  import RecordEncodingAllocationTest.*

  private val intSchema = Schema.create(Schema.Type.INT)

  // One summon per derived type, shared by the tests (each summon expands the derivation).
  private val primitivesSchema = AvroSchema[Primitives]
  private val primitivesEncoder = Encoder[Primitives]
  private val outerSchema = AvroSchema[Outer]
  private val outerEncoder = Encoder[Outer]

  private def roundTrip[A](value: A): A = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray))) {
      _.readObject().asInstanceOf[A]
    }
  }

  private def binary(schema: Schema, value: Any): Seq[Byte] = {
    val output = new ByteArrayOutputStream()
    val encoder = EncoderFactory.get().binaryEncoder(output, null)
    new GenericDatumWriter[Any](schema).write(value, encoder)
    encoder.flush()
    output.toByteArray.toSeq
  }

  test("direct primitive encoders return boxes of the same class and value") {
    val long = Schema.create(Schema.Type.LONG)
    Encoder[Int].encode(intSchema)(100001) shouldBe java.lang.Integer.valueOf(100001)
    Encoder[Int].encode(intSchema)(100001).getClass shouldBe classOf[java.lang.Integer]
    IntEncoder.encode(intSchema)(-7) shouldBe java.lang.Integer.valueOf(-7)
    Encoder[Long].encode(long)(200002L).getClass shouldBe classOf[java.lang.Long]
    Encoder[Double].encode(long)(3.25).getClass shouldBe classOf[java.lang.Double]
    Encoder[Float].encode(long)(4.5f).getClass shouldBe classOf[java.lang.Float]
    Encoder[Short].encode(long)(1001.toShort).getClass shouldBe classOf[java.lang.Short]
    Encoder[Byte].encode(long)(99.toByte).getClass shouldBe classOf[java.lang.Byte]
    Encoder[Boolean].encode(long)(true) shouldBe java.lang.Boolean.TRUE
    Encoder.LongEncoder.encode(long)(200002L) shouldBe java.lang.Long.valueOf(200002L)
    Encoder.DoubleEncoder.encode(long)(3.25) shouldBe java.lang.Double.valueOf(3.25)
    Encoder.FloatEncoder.encode(long)(4.5f) shouldBe java.lang.Float.valueOf(4.5f)
    Encoder.ShortEncoder.encode(long)(1001.toShort) shouldBe java.lang.Short.valueOf(1001.toShort)
    Encoder.ByteEncoder.encode(long)(99.toByte) shouldBe java.lang.Byte.valueOf(99.toByte)
    Encoder.BooleanEncoder.encode(long)(false) shouldBe java.lang.Boolean.FALSE
  }

  test("primitive encoders return the box they are given") {
    def check[T](encoder: Encoder[T], schemaType: Schema.Type, box: AnyRef): Unit = {
      // The erased view, as record fields and collections call the function.
      val encode = encoder.encode(Schema.create(schemaType)).asInstanceOf[Any => AnyRef]
      encode(box) should be theSameInstanceAs box
    }
    check(Encoder[Int], Schema.Type.INT, java.lang.Integer.valueOf(100001))
    check(IntEncoder, Schema.Type.INT, java.lang.Integer.valueOf(-100001))
    check(Encoder[Short], Schema.Type.INT, java.lang.Short.valueOf(1001.toShort))
    check(Encoder[Long], Schema.Type.LONG, java.lang.Long.valueOf(200002L))
    check(Encoder[Double], Schema.Type.DOUBLE, java.lang.Double.valueOf(3.25))
    check(Encoder[Float], Schema.Type.FLOAT, java.lang.Float.valueOf(4.5f))
  }

  test("primitive encoders keep their result for null and wrong inputs reached through erasure") {
    // An unchecked cast can hand any value to the erased apply(Object) method.
    val int = Encoder[Int].encode(intSchema).asInstanceOf[Any => AnyRef]
    val long = Encoder[Long].encode(intSchema).asInstanceOf[Any => AnyRef]
    val double = Encoder[Double].encode(intSchema).asInstanceOf[Any => AnyRef]
    val boolean = Encoder[Boolean].encode(intSchema).asInstanceOf[Any => AnyRef]
    // null unboxes to the zero value, as Scala's unboxing does.
    int(null) shouldBe java.lang.Integer.valueOf(0)
    long(null) shouldBe java.lang.Long.valueOf(0L)
    double(null) shouldBe java.lang.Double.valueOf(0.0)
    boolean(null) shouldBe java.lang.Boolean.FALSE
    // A box of another class still fails, as before.
    intercept[ClassCastException](int(java.lang.Long.valueOf(1L)))
    intercept[ClassCastException](long("text"))
  }

  test("primitive encoder functions stay serializable and work after restore") {
    val restoredInt = roundTrip(Encoder[Int].encode(intSchema))
    val restoredLong = roundTrip(Encoder[Long].encode(intSchema))
    restoredInt(100001) shouldBe java.lang.Integer.valueOf(100001)
    restoredLong(200002L) shouldBe java.lang.Long.valueOf(200002L)
    val restoredEncoder = roundTrip(Encoder[Double])
    restoredEncoder.encode(intSchema)(3.25) shouldBe java.lang.Double.valueOf(3.25)
  }

  test("record fields hold boxes of the expected class and value") {
    val record = primitivesEncoder.encode(primitivesSchema)(primitives).asInstanceOf[ImmutableRecord]
    record.values.map(_.getClass) shouldBe Seq(classOf[java.lang.Integer], classOf[java.lang.Long],
      classOf[java.lang.Double], classOf[java.lang.Float], classOf[java.lang.Short],
      classOf[java.lang.Byte], classOf[java.lang.Boolean])
    record.values shouldBe Seq(100001, 200002L, 3.25, 4.5f, 1001.toShort, 99.toByte, true)
  }

  test("an encoded record equals, hashes and prints like a hand-built ImmutableRecord") {
    val encoded = primitivesEncoder.encode(primitivesSchema)(primitives)
    val values = Vector(100001, 200002L, 3.25, 4.5f, 1001.toShort, 99.toByte, true)
    val expected = ImmutableRecord(primitivesSchema, values)
    encoded shouldBe expected
    encoded.hashCode shouldBe expected.hashCode
    encoded.toString shouldBe s"ImmutableRecord($primitivesSchema,ArraySeq(100001, 200002, 3.25, 4.5, 1001, 99, true))"
    val ImmutableRecord(schema, matched) = encoded.asInstanceOf[ImmutableRecord]
    schema shouldBe primitivesSchema
    matched shouldBe values
  }

  test("nested records encode to the same Avro bytes as hand-built generic records") {
    val encoded = outerEncoder.encode(outerSchema)(Outer(Small(1001, 2002L), Small(3003, 4004L), "label"))
    val smallSchema = outerSchema.getField("left").schema()
    def small(number: Int, total: Long) = {
      val record = new GenericData.Record(smallSchema)
      record.put("number", number)
      record.put("total", total)
      record
    }
    val expected = new GenericData.Record(outerSchema)
    expected.put("left", small(1001, 2002L))
    expected.put("right", small(3003, 4004L))
    expected.put("label", "label")
    binary(outerSchema, encoded) shouldBe binary(outerSchema, expected)
  }

  test("prepared record encoders produce independent records on every call") {
    val encode = outerEncoder.encode(outerSchema)
    val first = encode(Outer(Small(1, 2L), Small(3, 4L), "a")).asInstanceOf[IndexedRecord]
    val second = encode(Outer(Small(5, 6L), Small(7, 8L), "b")).asInstanceOf[IndexedRecord]
    first.get(0).asInstanceOf[IndexedRecord].get(0) shouldBe java.lang.Integer.valueOf(1)
    second.get(0).asInstanceOf[IndexedRecord].get(0) shouldBe java.lang.Integer.valueOf(5)
    first.get(2).toString shouldBe "a"
  }

  test("renamed fields are matched by their Avro name in schema order") {
    val schema = SchemaBuilder.record("Renamed").namespace(classOf[Renamed].getPackageName)
      .fields().requiredInt("other").requiredLong("wire").endRecord()
    val encoded = Encoder[Renamed].encode(schema)(Renamed(200002L, 100001)).asInstanceOf[IndexedRecord]
    encoded.get(0) shouldBe java.lang.Integer.valueOf(100001)
    encoded.get(1) shouldBe java.lang.Long.valueOf(200002L)
  }

  test("a schema field without a case class parameter fails when the encoder is prepared") {
    val schema = SchemaBuilder.record("Small").fields()
      .requiredInt("number").requiredLong("missing").endRecord()
    val error = intercept[Avro4sConfigurationException](Encoder[Small].encode(schema))
    error.getMessage shouldBe "Unable to find case class parameter for field missing"
  }

  test("a schema that omits a parameter encodes only the schema's fields") {
    val schema = SchemaBuilder.record("Small").fields().requiredLong("total").endRecord()
    val encoded = Encoder[Small].encode(schema)(Small(100001, 200002L)).asInstanceOf[ImmutableRecord]
    encoded.values shouldBe Seq(200002L)
  }

  test("options, collections and contramapped encoders built on primitives keep their results") {
    val schema = AvroSchema[Boxed]
    val encoded = Encoder[Boxed].encode(schema)(Boxed(Some(100001), List(200002L, 300003L), LocalDate.ofEpochDay(20000)))
      .asInstanceOf[IndexedRecord]
    encoded.get(0) shouldBe java.lang.Integer.valueOf(100001)
    encoded.get(1) shouldBe java.util.List.of(java.lang.Long.valueOf(200002L), java.lang.Long.valueOf(300003L))
    encoded.get(2) shouldBe java.lang.Integer.valueOf(20000)
    encoded.get(2).getClass shouldBe classOf[java.lang.Integer]
    Encoder[Boxed].encode(schema)(Boxed(None, Nil, LocalDate.ofEpochDay(0))).asInstanceOf[IndexedRecord].get(0) shouldBe null
  }

  test("a one-field record equals, hashes and prints like a hand-built record") {
    val oneSchema = AvroSchema[One]
    val one = Encoder[One].encode(oneSchema)(One(100001))
    one shouldBe ImmutableRecord(oneSchema, List(100001))
    one.hashCode shouldBe ImmutableRecord(oneSchema, List(100001)).hashCode
    one.toString shouldBe s"ImmutableRecord($oneSchema,ArraySeq(100001))"
  }

  test("an eight-field record keeps Seq equality, hashing and text") {
    val schema = AvroSchema[Eight]
    val encoded = Encoder[Eight].encode(schema)(Eight(1, 2, 3, 4, 5, 6, 7, 1008)).asInstanceOf[ImmutableRecord]
    val expected = ImmutableRecord(schema, Vector(1, 2, 3, 4, 5, 6, 7, 1008))
    encoded shouldBe expected
    expected shouldBe encoded
    encoded.hashCode shouldBe expected.hashCode
    encoded.values.hashCode shouldBe Vector(1, 2, 3, 4, 5, 6, 7, 1008).hashCode
    encoded.values.toList shouldBe List(1, 2, 3, 4, 5, 6, 7, 1008)
    encoded.values.length shouldBe 8
    encoded.toString shouldBe s"ImmutableRecord($schema,ArraySeq(1, 2, 3, 4, 5, 6, 7, 1008))"
    encoded.get("h") shouldBe java.lang.Integer.valueOf(1008)
  }

  test("a nine-field record keeps Seq equality, hashing and text") {
    val schema = AvroSchema[Nine]
    val encoded = Encoder[Nine].encode(schema)(Nine(1, 2, 3, 4, 5, 6, 7, 8, 1009)).asInstanceOf[ImmutableRecord]
    val expected = ImmutableRecord(schema, Vector(1, 2, 3, 4, 5, 6, 7, 8, 1009))
    encoded shouldBe expected
    encoded.hashCode shouldBe expected.hashCode
    encoded.toString shouldBe s"ImmutableRecord($schema,ArraySeq(1, 2, 3, 4, 5, 6, 7, 8, 1009))"
  }

  test("reading a field index outside the record throws the same exception as an array") {
    val record = outerEncoder.encode(outerSchema)(Outer(Small(1, 2L), Small(3, 4L), "a")).asInstanceOf[ImmutableRecord]
    // Only the class: the JVM makes the message, and leaves it out once such a failure is hot.
    intercept[ArrayIndexOutOfBoundsException](record.get(3))
    intercept[ArrayIndexOutOfBoundsException](record.get(-1))
  }

  test("encoded records and prepared record functions survive Java serialization") {
    val encode = outerEncoder.encode(outerSchema)
    val value = Outer(Small(100001, 200002L), Small(3, 4L), "label")
    val record = encode(value)
    roundTrip(record) shouldBe record
    roundTrip(encode)(value) shouldBe record
  }

  test("of two parameters with the same name, the first is written") {
    val schema = SchemaBuilder.record("SameName").fields().requiredInt("x").endRecord()
    Encoder[SameName].encode(schema)(SameName(1, 2)).asInstanceOf[ImmutableRecord].get(0) shouldBe Integer.valueOf(1)
  }

  test("fields are encoded in schema order and a failing field encoder surfaces at the call") {
    val calls = scala.collection.mutable.ListBuffer.empty[Int]
    given Encoder[Int] = Encoder { value =>
      calls += value
      if (value == 13) throw new IllegalStateException("thirteen")
      java.lang.Integer.valueOf(value)
    }
    val schema = SchemaBuilder.record("Traced").fields()
      .requiredInt("third").requiredInt("first").requiredInt("second").endRecord()
    val encode = Encoder[Traced].encode(schema)
    encode(Traced(1, 2, 3)).asInstanceOf[ImmutableRecord].values shouldBe Seq(3, 1, 2)
    calls.toList shouldBe List(3, 1, 2)
    calls.clear()
    intercept[IllegalStateException](encode(Traced(1, 13, 3))).getMessage shouldBe "thirteen"
    calls.toList shouldBe List(3, 1, 13)
  }
}
