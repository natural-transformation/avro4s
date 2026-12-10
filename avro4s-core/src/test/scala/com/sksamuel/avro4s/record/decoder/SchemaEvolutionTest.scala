package com.sksamuel.avro4s.record.decoder

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroTypeException, Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream

/**
  * Reading data written with an older (writer) schema into a newer (reader) case class.
  *
  * Byte streams given a reader schema delegate to Avro's own schema resolution. Decoding an
  * in-memory GenericRecord is name based: it handles added, removed and aliased fields, but not
  * the full Avro resolution rules (enum defaults, union branch matching).
  */
object SchemaEvolutionTest {
  // the same record ("evolution.Person") across three versions
  @AvroName("Person") @AvroNamespace("evolution")
  case class PersonV1(name: String)

  @AvroName("Person") @AvroNamespace("evolution")
  case class PersonV2(name: String, age: Int = 18)

  @AvroName("Person") @AvroNamespace("evolution")
  case class PersonV3(@AvroAlias("name") fullName: String, age: Int = 18)

  @AvroName("Person") @AvroNamespace("evolution")
  case class PersonWithOption(name: String, nickname: Option[String])

  @AvroName("Person") @AvroNamespace("evolution")
  case class PersonRequiredAge(name: String, age: Int)

  @AvroName("Person") @AvroNamespace("evolution")
  case class PersonWithLongAge(name: String, age: Long)

  // a renamed record type: Avro requires the reader to alias the writer's full name
  @AvroNamespace("evolution")
  case class Customer(@AvroAlias("name") fullName: String)

  @AvroNamespace("evolution") @AvroAlias("evolution.Person")
  case class AliasedCustomer(@AvroAlias("name") fullName: String)

  @AvroName("Person") @AvroNamespace("elsewhere")
  case class MovedPerson(name: String)

  // a required field was added to a nested record
  @AvroName("Address") @AvroNamespace("evolution") case class AddressV1(street: String)
  @AvroName("Address") @AvroNamespace("evolution") case class AddressV2(street: String, zip: String)
  @AvroName("Client") @AvroNamespace("evolution")
  case class ClientV1(id: Int, address: Option[AddressV1] = None, others: List[AddressV1] = Nil)
  @AvroName("Client") @AvroNamespace("evolution")
  case class ClientV2(id: Int, address: Option[AddressV2] = None, others: List[AddressV2] = Nil)

  // fields that were required in older data, and fields that were optional
  @AvroName("Person") @AvroNamespace("evolution")
  case class PersonWithNickname(name: String, nickname: String)

  @AvroName("Person") @AvroNamespace("evolution")
  case class PersonAllOptional(@AvroAlias("name") fullName: Option[String], age: Option[Int])

  case class Required(tags: List[String], scores: Map[String, Int], person: PersonV1)
  @AvroName("Required")
  case class Relaxed(tags: List[Option[String]], scores: Map[String, Option[Int]], person: Option[PersonV1])

  @AvroName("Person") @AvroNamespace("evolution")
  case class PersonWithId(name: String, id: java.util.UUID = java.util.UUID.randomUUID())

  // a required field of each primitive type, missing from the writer's data
  case class MissingBoolean(a: String, x: Boolean)
  case class MissingByte(a: String, x: Byte)
  case class MissingShort(a: String, x: Short)
  case class MissingFloat(a: String, x: Float)
  case class MissingDouble(a: String, x: Double)
  case class MissingString(a: String, x: String)
  case class MissingInt(a: String, x: Int)
  case class MissingLong(a: String, x: Long)

  case class OptionalStringTest(a: String, b: Option[String])
  case class DefaultStringTest(a: String, b: String = "foo")
}

class SchemaEvolutionTest extends AnyFunSuite with Matchers {
  import SchemaEvolutionTest.*

  private def data[T: Encoder: SchemaFor](values: T*): Array[Byte] = {
    val baos = new ByteArrayOutputStream()
    val out = AvroOutputStream.data[T].to(baos).build()
    values.foreach(out.write)
    out.close()
    baos.toByteArray
  }

  private def binary[T: Encoder: SchemaFor](values: T*): Array[Byte] = {
    val baos = new ByteArrayOutputStream()
    val out = AvroOutputStream.binary[T].to(baos).build()
    values.foreach(out.write)
    out.close()
    baos.toByteArray
  }

  private def json[T: Encoder: SchemaFor](value: T): Array[Byte] = {
    val baos = new ByteArrayOutputStream()
    val out = AvroOutputStream.json[T].to(baos).build()
    out.write(value)
    out.close()
    baos.toByteArray
  }

  // ---- data files (writer schema embedded) ----

  test("data stream with a reader schema fills an added field from its default") {
    val bytes = data(PersonV1("ann"), PersonV1("bob"))
    AvroInputStream.data[PersonV2].from(bytes).buildWithReaderSchema(AvroSchema[PersonV2]).iterator.toList shouldBe
      List(PersonV2("ann", 18), PersonV2("bob", 18))
  }

  test("data stream with a reader schema follows a field alias") {
    val bytes = data(PersonV1("ann"))
    AvroInputStream.data[PersonV3].from(bytes).buildWithReaderSchema(AvroSchema[PersonV3]).iterator.toList shouldBe
      List(PersonV3("ann", 18))
  }

  test("data stream with a reader schema promotes int to long") {
    val bytes = data(PersonRequiredAge("ann", 42))
    AvroInputStream.data[PersonWithLongAge].from(bytes).buildWithReaderSchema(AvroSchema[PersonWithLongAge])
      .iterator.toList shouldBe List(PersonWithLongAge("ann", 42L))
  }

  test("data stream with a reader schema ignores a removed field") {
    val bytes = data(PersonV2("ann", 40))
    AvroInputStream.data[PersonV1].from(bytes).buildWithReaderSchema(AvroSchema[PersonV1]).iterator.toList shouldBe
      List(PersonV1("ann"))
  }

  test("data stream without schemas fills an added field from its scala default") {
    val bytes = data(PersonV1("ann"))
    AvroInputStream.data[PersonV2].from(bytes).build.iterator.toList shouldBe List(PersonV2("ann", 18))
  }

  test("data stream without schemas decodes an added option field as None") {
    val bytes = data(PersonV1("ann"))
    AvroInputStream.data[PersonWithOption].from(bytes).build.iterator.toList shouldBe
      List(PersonWithOption("ann", None))
  }

  test("data stream without schemas follows a field alias") {
    val bytes = data(PersonV1("ann"))
    AvroInputStream.data[PersonV3].from(bytes).build.iterator.toList shouldBe List(PersonV3("ann", 18))
  }

  test("data stream without schemas reads fields that became optional") {
    val bytes = data(PersonRequiredAge("ann", 42), PersonRequiredAge("bob", 43))
    AvroInputStream.data[PersonAllOptional].from(bytes).build.iterator.toList shouldBe
      List(PersonAllOptional(Some("ann"), Some(42)), PersonAllOptional(Some("bob"), Some(43)))
  }

  test("data stream without schemas reads elements, map values and records that became optional") {
    val bytes = data(Required(List("a"), Map("x" -> 1), PersonV1("ann")))
    AvroInputStream.data[Relaxed].from(bytes).build.iterator.toList shouldBe
      List(Relaxed(List(Some("a")), Map("x" -> Some(1)), Some(PersonV1("ann"))))
  }

  test("data stream without schemas reads a field that became required, where it has a value") {
    val bytes = data(PersonWithOption("ann", Some("annie")))
    AvroInputStream.data[PersonWithNickname].from(bytes).build.iterator.toList shouldBe List(PersonWithNickname("ann", "annie"))
  }

  test("data stream without schemas reports an added required field by name") {
    val bytes = data(PersonV1("ann"))
    val e = intercept[Avro4sDecodingException] {
      AvroInputStream.data[PersonRequiredAge].from(bytes).build.iterator.toList
    }
    e.getMessage should include("\"age\"")
    e.getMessage should include("@AvroAlias")
  }

  test("data stream without schemas reports a required field that was added to a nested record") {
    val bytes = data(ClientV1(1, Some(AddressV1("Main st")), List(AddressV1("Side st"))))
    val e = intercept[Avro4sDecodingException] {
      AvroInputStream.data[ClientV2].from(bytes).build.iterator.toList
    }
    // Not the default of the field with the record.
    e.getMessage should include("\"zip\"")
    AvroInputStream.data[ClientV2].from(bytes).build.tryIterator.take(10).map(_.isFailure).toList shouldBe List(true)
    // Without a nested record there is nothing missing.
    AvroInputStream.data[ClientV2].from(data(ClientV1(1, None, Nil))).build.iterator.toList shouldBe List(ClientV2(1, None, Nil))
  }

  test("data stream with explicit writer and reader schemas follows a field alias") {
    val bytes = data(PersonV1("ann"))
    AvroInputStream.data[PersonV3].from(bytes).build(AvroSchema[PersonV1], AvroSchema[PersonV3]).iterator.toList shouldBe
      List(PersonV3("ann", 18))
  }

  test("a renamed record type needs an alias for the writer's full name") {
    val bytes = data(PersonV1("ann"))
    intercept[AvroTypeException] {
      AvroInputStream.data[Customer].from(bytes).buildWithReaderSchema(AvroSchema[Customer]).iterator.toList
    }
    AvroInputStream.data[AliasedCustomer].from(bytes).buildWithReaderSchema(AvroSchema[AliasedCustomer])
      .iterator.toList shouldBe List(AliasedCustomer("ann"))
  }

  test("a record type that only moved to another namespace needs no alias") {
    val bytes = data(PersonV1("ann"))
    AvroInputStream.data[MovedPerson].from(bytes).buildWithReaderSchema(AvroSchema[MovedPerson])
      .iterator.toList shouldBe List(MovedPerson("ann"))
  }

  // ---- binary and json (writer schema supplied by the caller) ----

  test("binary stream resolves an added field and a field alias") {
    val bytes = binary(PersonV1("ann"))
    AvroInputStream.binary[PersonV3].from(bytes).build(AvroSchema[PersonV1], AvroSchema[PersonV3]).iterator.toList shouldBe
      List(PersonV3("ann", 18))
  }

  test("json stream uses the reader schema") {
    val bytes = json(PersonV1("ann"))
    AvroInputStream.json[PersonV2].from(bytes).build(AvroSchema[PersonV1], AvroSchema[PersonV2]).iterator.toList shouldBe
      List(PersonV2("ann", 18))
  }

  test("json stream follows a field alias") {
    val bytes = json(PersonV1("ann"))
    AvroInputStream.json[PersonV3].from(bytes).build(AvroSchema[PersonV1], AvroSchema[PersonV3]).iterator.toList shouldBe
      List(PersonV3("ann", 18))
  }

  test("json stream reports a writer schema that cannot be resolved instead of returning nothing") {
    val bytes = json(PersonV1("ann"))
    intercept[AvroTypeException] {
      AvroInputStream.json[PersonRequiredAge].from(bytes).build(AvroSchema[PersonV1], AvroSchema[PersonRequiredAge])
        .iterator.toList
    }
    val tries = AvroInputStream.json[PersonRequiredAge].from(bytes)
      .build(AvroSchema[PersonV1], AvroSchema[PersonRequiredAge]).tryIterator.toList
    tries should have size 1
    tries.head.failed.get shouldBe an[AvroTypeException]
  }

  test("json stream reads every value up to the end of input") {
    val baos = new ByteArrayOutputStream()
    val out = AvroOutputStream.json[PersonV1].to(baos).build()
    out.write(PersonV1("ann"))
    out.write(PersonV1("bob"))
    out.close()
    AvroInputStream.json[PersonV1].from(baos.toByteArray).build(AvroSchema[PersonV1], AvroSchema[PersonV1])
      .iterator.toList shouldBe List(PersonV1("ann"), PersonV1("bob"))
  }

  test("the two-argument json stream reads with the writer schema as the reader schema") {
    val schema = AvroSchema[PersonV1]
    val viaApply = AvroJsonInputStream[PersonV1](new java.io.ByteArrayInputStream(json(PersonV1("ann"))), schema)
    viaApply.readerSchema shouldBe theSameInstanceAs(schema)
    viaApply.iterator.toList shouldBe List(PersonV1("ann"))
    val viaNew = new AvroJsonInputStream[PersonV1](new java.io.ByteArrayInputStream(json(PersonV1("bob"))), schema)
    viaNew.readerSchema shouldBe theSameInstanceAs(schema)
    viaNew.iterator.toList shouldBe List(PersonV1("bob"))
  }

  // ---- in-memory GenericRecords ----

  test("when decoding, if the record and schema are missing a field and the target has a scala default, use that") {
    val record = ToRecord[PersonV1](AvroSchema[PersonV1]).to(PersonV1("foo"))
    FromRecord[PersonV2](AvroSchema[PersonV2]).from(record) shouldBe PersonV2("foo", 18)
  }

  test("when decoding, if the record is missing a field that is present in the schema with a default, use the default from the schema") {
    val schema = SchemaBuilder.record("foo").fields().requiredString("a").endRecord()
    val record = new GenericData.Record(schema)
    record.put("a", new Utf8("hello"))
    Decoder[DefaultStringTest].decode(AvroSchema[DefaultStringTest])(record) shouldBe DefaultStringTest("hello")
  }

  test("when decoding, if the record is missing a field that is present in the schema and the type is option, then set to None") {
    val schema = SchemaBuilder.record("foo").fields().requiredString("a").endRecord()
    val record = new GenericData.Record(schema)
    record.put("a", new Utf8("hello"))
    Decoder[OptionalStringTest].decode(AvroSchema[OptionalStringTest])(record) shouldBe OptionalStringTest("hello", None)
  }

  test("a decoder prepared with the writer's schema uses scala defaults and None for missing fields") {
    val schema = SchemaBuilder.record("foo").fields().requiredString("a").endRecord()
    val record = new GenericData.Record(schema)
    record.put("a", new Utf8("hello"))
    Decoder[DefaultStringTest].decode(schema)(record) shouldBe DefaultStringTest("hello")
    Decoder[OptionalStringTest].decode(schema)(record) shouldBe OptionalStringTest("hello", None)
  }

  test("a decoder prepared with an older schema still reads the field from a newer record") {
    val decode = Decoder[PersonV2].decode(AvroSchema[PersonV1])
    decode(ToRecord[PersonV1](AvroSchema[PersonV1]).to(PersonV1("ann"))) shouldBe PersonV2("ann", 18)
    decode(ToRecord[PersonV2](AvroSchema[PersonV2]).to(PersonV2("bob", 40))) shouldBe PersonV2("bob", 40)
    decode(ToRecord[PersonV1](AvroSchema[PersonV1]).to(PersonV1("cy"))) shouldBe PersonV2("cy", 18)
  }

  test("a scala default is evaluated for each record that lacks the field") {
    val bytes = data(PersonV1("ann"), PersonV1("bob"))
    val people = AvroInputStream.data[PersonWithId].from(bytes).build.iterator.toList
    people.map(_.name) shouldBe List("ann", "bob")
    people.map(_.id).distinct should have size 2
  }

  test("@AvroAlias is used when a record has the field under its old name") {
    val record = ToRecord[PersonV1](AvroSchema[PersonV1]).to(PersonV1("ann"))
    FromRecord[PersonV3](AvroSchema[PersonV3]).from(record) shouldBe PersonV3("ann", 18)
  }

  test("the current name wins over an alias when a record has both") {
    val schema = SchemaBuilder.record("Person").namespace("evolution").fields()
      .requiredString("name").requiredString("fullName").requiredInt("age").endRecord()
    val record = new GenericData.Record(schema)
    record.put("name", new Utf8("old"))
    record.put("fullName", new Utf8("new"))
    record.put("age", 3)
    FromRecord[PersonV3](AvroSchema[PersonV3]).from(record) shouldBe PersonV3("new", 3)
  }

  test("a record missing a required field fails with a decoding error naming the field") {
    val record = ToRecord[PersonV1](AvroSchema[PersonV1]).to(PersonV1("ann"))
    val e = intercept[Avro4sDecodingException] {
      FromRecord[PersonRequiredAge](AvroSchema[PersonRequiredAge]).from(record)
    }
    e.getMessage should include("\"age\"")
  }

  // Before 5.4.0 these decoded Boolean as false and Byte as 0 without an error, and threw
  // MatchError (Short, Float, Double) or NullPointerException (String).
  test("a missing required field of any primitive type fails with a decoding error naming the field") {
    val schema = SchemaBuilder.record("w").fields().requiredString("a").endRecord()
    val record = new GenericData.Record(schema)
    record.put("a", new Utf8("hello"))
    def check[T](using decoder: Decoder[T], schemaFor: SchemaFor[T]) = {
      val e = intercept[Avro4sDecodingException](decoder.decode(schemaFor.schema)(record))
      e.getMessage should include("\"x\"")
    }
    check[MissingBoolean]
    check[MissingByte]
    check[MissingShort]
    check[MissingFloat]
    check[MissingDouble]
    check[MissingString]
    check[MissingInt]
    check[MissingLong]
  }

  test("a record with an extra field ignores it") {
    val record = ToRecord[PersonV2](AvroSchema[PersonV2]).to(PersonV2("ann", 40))
    FromRecord[PersonV1](AvroSchema[PersonV1]).from(record) shouldBe PersonV1("ann")
  }
}
