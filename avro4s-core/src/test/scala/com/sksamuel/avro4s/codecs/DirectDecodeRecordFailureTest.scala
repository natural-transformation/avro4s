package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.util.UUID

object DirectDecodeRecordFailureTest {
  // A "required" parameter, written as a default that throws.
  case class Account(id: UUID = throw new IllegalStateException("id is required"), n: Int, owner: String)
  case class Accounts(first: Account, n: Int)

  // A class without fields that cannot be constructed.
  case class Closed() {
    throw new IllegalStateException("closed")
  }
  case class Door(name: String, closed: Closed, n: Int)
  case class DoorWithDefault(name: String, closed: Option[Closed] = None, n: Int)
  case class Doors(name: String, doors: List[Closed], n: Int)

  // A transient parameter is decoded as None, which fails the cast to these types.
  case class TransientFirst(@AvroTransient skip: Int, n: Int, s: String)
  case class TransientInside(n: Int, @AvroTransient skip: String, s: String)
}

/**
  * Failures that happen between two fields of a record, or after its last field, must also
  * consume the whole record. Otherwise the stream reads the next record from the middle of
  * this one. Each test compares the direct path with the generic path, on the same bytes.
  */
class DirectDecodeRecordFailureTest extends AnyFunSuite with Matchers {
  import DirectDecodeRecordFailureTest.*
  import DirectDecodeSupport.*

  private val good = "123e4567-e89b-12d3-a456-426614174000"

  private lazy val accountDecoder = Decoder[Account]

  private val accountSchema = SchemaBuilder.record("Account").fields()
    .requiredString("id").requiredInt("n").requiredString("owner").endRecord()
  private val reorderedSchema = SchemaBuilder.record("Account").fields()
    .requiredInt("n").requiredString("id").requiredString("owner").endRecord()

  private def accounts(schema: Schema): Seq[GenericData.Record] =
    Seq(good, "oops", good, good).zipWithIndex.map((id, i) => recordOf(schema, "id" -> id, "n" -> i, "owner" -> s"owner-$i"))

  /** The outcomes of the direct path, which must be those of the generic path. */
  private def sameOutcomes[T](decoder: Decoder[T], schema: Schema, records: Seq[GenericData.Record]): List[Any] = {
    val (generic, direct) = bothStreams(decoder, schema, binaryOf(schema, records*))
    direct shouldBe generic
    direct.size shouldBe records.size
    direct
  }

  for ((name, schema) <- Seq("the constructor's order" -> accountSchema, "another order" -> reorderedSchema))
    test(s"a parameter default that throws fails its record only, with the fields in $name") {
      val read = sameOutcomes(accountDecoder, schema, accounts(schema))
      read(1) shouldBe Left((classOf[IllegalStateException], "id is required"))
      read(2).asInstanceOf[Either[Any, Any]].isRight shouldBe true
    }

  test("a data stream ends after a parameter default that throws, also inside a nested record") {
    val schema = SchemaBuilder.record("Accounts").fields().name("first").`type`(accountSchema).noDefault().requiredInt("n").endRecord()
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[Any](new GenericDatumWriter[Any](schema)).create(schema, out)
    accounts(accountSchema).foreach(a => writer.append(recordOf(schema, "first" -> a, "n" -> 72)))
    writer.close()
    val decoder = Decoder[Accounts]
    // A stream that stays inside a record never ends.
    val read = AvroInputStream.data[Accounts](using decoder).from(out.toByteArray).build.tryIterator.take(20).toList
    val id = UUID.fromString(good)
    read.map(_.toOption) shouldBe List(Some(Accounts(Account(id, 0, "owner-0"), 72)), None,
      Some(Accounts(Account(id, 2, "owner-2"), 72)), Some(Accounts(Account(id, 3, "owner-3"), 72)))
  }

  test("a class without fields whose constructor throws fails its record only") {
    val schema = AvroSchema[Door]
    val closed = schema.getField("closed").schema()
    val records = (1 to 3).map(i => recordOf(schema, "name" -> s"door-$i", "closed" -> recordOf(closed), "n" -> i))
    sameOutcomes(Decoder[Door], schema, records).distinct shouldBe List(Left((classOf[IllegalStateException], "closed")))
  }

  test("a class without fields whose constructor throws takes the default of its parameter") {
    val schema = AvroSchema[DoorWithDefault]
    val closed = schema.getField("closed").schema().getTypes.get(1)
    val records = (1 to 3).map(i => recordOf(schema, "name" -> s"door-$i", "closed" -> recordOf(closed), "n" -> i))
    sameOutcomes(Decoder[DoorWithDefault], schema, records) shouldBe
      (1 to 3).map(i => Right(normalize(DoorWithDefault(s"door-$i", None, i)))).toList
  }

  test("a class without fields whose constructor throws fails inside a list") {
    val schema = AvroSchema[Doors]
    val closed = schema.getField("doors").schema().getElementType
    val records = (1 to 3).map(i =>
      recordOf(schema, "name" -> s"door-$i", "doors" -> java.util.List.of(recordOf(closed), recordOf(closed)), "n" -> i))
    sameOutcomes(Decoder[Doors], schema, records)
  }

  test("a transient first parameter that is not an Option fails every record, and the stream ends") {
    val schema = AvroSchema[TransientFirst]
    sameOutcomes(Decoder[TransientFirst], schema, (1 to 3).map(i => recordOf(schema, "n" -> i, "s" -> s"s$i")))
  }

  test("a transient parameter that is not an Option, between two fields, fails every record, and the stream ends") {
    val schema = AvroSchema[TransientInside]
    sameOutcomes(Decoder[TransientInside], schema, (1 to 3).map(i => recordOf(schema, "n" -> i, "s" -> s"s$i")))
  }
}
