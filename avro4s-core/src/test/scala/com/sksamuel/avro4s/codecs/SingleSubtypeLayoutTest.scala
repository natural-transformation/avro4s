package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.SingleSubtypeLayouts.*
import com.sksamuel.avro4s.codecs.SingleSubtypeModel.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import scala.jdk.CollectionConverters.*
import scala.util.Try

/**
  * A sealed trait with one record subtype, in both layouts: the one-branch union of 5.1.0 and the
  * bare record since 5.2.0. The files come from those versions and from fastavro. The suite asserts
  * values and bytes only, so it also runs with Avro's classic reader (`-Dorg.apache.avro.fastread=false`).
  */
class SingleSubtypeLayoutTest extends AnyFunSuite with Matchers {

  private val formats = List(AvroFormat.Binary -> "bin", AvroFormat.Json -> "json")

  // ---- the fixtures ----

  test("the fixtures are what they say") {
    val stored = text("stored.txt").linesIterator.toList.map(_.split(": ", 2)).groupMap(_(0))(_(1))
    for (version <- List(Union, Bare); name <- fixtures.map(_.name) :+ "only"; from <- List("", "external/"))
      withClue(s"$from$version/$name: ") {
        val (schema, records) = plain(bytes(s"$from$version/$name.avro"))
        schema shouldBe schemaOf(version, name)
        records shouldBe stored(name)
      }
    hex(bytes(s"$Union/event.bin")) shouldBe "00 02 61 0e 00 00 02"
    hex(bytes(s"$Bare/event.bin")) shouldBe "02 61 0e 00 02"
  }

  // ---- the bare record stays the default ----

  private def writes[T](fixture: Fixture[T], layout: Layout, version: String): Unit = {
    val codecs = fixture.codecs(layout)
    codecs.schema shouldBe schemaOf(version, fixture.name)
    for ((format, extension) <- formats) withClue(s"$format: ") {
      write(format, codecs, codecs.schema, fixture.values).toSeq shouldBe bytes(s"$version/${fixture.name}.$extension").toSeq
    }
    // A data file has a random sync marker, so compare its header and its records.
    plain(write(AvroFormat.Data, codecs, codecs.schema, fixture.values)) shouldBe plain(bytes(s"$version/${fixture.name}.avro"))
  }

  private def reads[T](fixture: Fixture[T], layout: Layout, written: String, reader: String): Unit = {
    val codecs = fixture.codecs(layout)
    val (writerSchema, readerSchema) = (schemaOf(written, fixture.name), schemaOf(reader, fixture.name))
    for (decoder <- List(codecs.decoder, codecs.decoder.strict)) {
      for ((format, extension) <- formats) withClue(s"$format: ") {
        val data = bytes(s"$written/${fixture.name}.$extension")
        read(source(format, decoder, data).build(writerSchema, readerSchema)) shouldBe fixture.values
      }
      for (from <- List("", "external/")) withClue(s"$from data file: ") {
        val data = bytes(s"$from$written/${fixture.name}.avro")
        read(source(AvroFormat.Data, decoder, data).buildWithReaderSchema(readerSchema)) shouldBe fixture.values
      }
    }
    val json = bytes(s"external/$written/${fixture.name}.json")
    read(source(AvroFormat.Json, codecs.decoder, json).build(writerSchema, readerSchema)) shouldBe fixture.values
  }

  private def readsHeaderOnly[T](fixture: Fixture[T], layout: Layout, written: String): Unit =
    for (from <- List("", "external/")) withClue(s"$from data file: ") {
      val data = bytes(s"$from$written/${fixture.name}.avro")
      read(source(AvroFormat.Data, fixture.codecs(layout).decoder, data).build) shouldBe fixture.values
    }

  for (fixture <- fixtures) {
    test(s"${fixture.name}: the derived codecs write and read the bare record") {
      writes(fixture, default, Bare)
      reads(fixture, default, written = Bare, reader = Bare)
      readsHeaderOnly(fixture, default, Bare)
    }

    test(s"${fixture.name}: the derived codecs read the files of 5.1.0 with both schemas") {
      reads(fixture, default, written = Union, reader = Bare)
    }
  }

  test("inside a record, the writer schema alone is enough for the derived codecs") {
    for (fixture <- fixtures.filter(f => Set("envelope", "batch")(f.name))) withClue(s"${fixture.name}: ") {
      reads(fixture, default, written = Union, reader = Union)
      readsHeaderOnly(fixture, default, Union)
    }
  }

  // ---- the layout of 5.1.0 by choice ----

  for ((name, layout) <- unions; fixture <- fixtures) test(s"${fixture.name}: $name writes and reads the files of 5.1.0") {
    writes(fixture, layout, Union)
    for (version <- List(Union, Bare)) readsHeaderOnly(fixture, layout, version)
    // It also reads new data, and it accepts the bare record as the reader schema.
    for (written <- List(Union, Bare); reader <- List(Union, Bare)) withClue(s"$written as $reader: ") {
      reads(fixture, layout, written, reader)
    }
  }

  test("an Option and an Either have the same layout, with and without the choice") {
    // 5.1.0 derived these unions too, but could not write them.
    for ((name, layout) <- layouts) withClue(s"$name: ") {
      def check[T](codecs: Typed[T], branches: String*)(values: (T, String)*): Unit = {
        codecs.schema.getTypes.asScala.map(_.getName) shouldBe branches
        for ((value, expected) <- values) {
          val data = write(AvroFormat.Binary, codecs, codecs.schema, List(value))
          hex(data) shouldBe expected
          read(source(AvroFormat.Binary, codecs.decoder, data).build(codecs.schema, codecs.schema)) shouldBe List(value)
        }
      }
      check(layout.option, "null", "Created")(None -> "00", Some(first) -> "02 02 61 0e")
      check(layout.right, "string", "Created")(Left("a") -> "00 02 61", Right(first) -> "02 02 61 0e")
      check(layout.left, "Created", "string")(Left(first) -> "00 02 61 0e", Right("a") -> "02 02 61")
      layout.event.encoder.isUnionEncoder shouldBe false
      layout.event.decoder.isUnionDecoder shouldBe false
    }
  }

  test("the example of the migration guide reads and writes the old bytes") {
    LegacyEventIO.schema shouldBe schemaOf(Union, "event")
    LegacyEventIO.readOne(bytes(s"$Union/event.bin")) shouldBe first
    val out = new java.io.ByteArrayOutputStream()
    val stream = LegacyEventIO.output.to(out).build()
    stream.write(first)
    stream.close()
    hex(out.toByteArray) shouldBe "00 02 61 0e"
  }

  // ---- why the writer schema is needed ----

  test("the bare schema alone misreads the old bytes without an error, even in strict mode") {
    val codecs = default.event
    val old = bytes(s"$Union/event.bin").take(4)
    for (decoder <- List(codecs.decoder, codecs.decoder.strict))
      read(source(AvroFormat.Binary, decoder, old).build(codecs.schema, codecs.schema), limit = 1) shouldBe List(Created("", 1L))

    // In a record, the next field is wrong as well.
    val envelope = default.envelope
    read(source(AvroFormat.Binary, envelope.decoder, bytes(s"$Union/envelope.bin").take(5))
      .build(envelope.schema, envelope.schema), limit = 1) shouldBe List(Envelope(Created("", 1L), -49))
  }

  test("some bytes are a valid value in both layouts") {
    final case class Count(number: Long, name: String)
    val record = AvroSchema[Count]
    val union = org.apache.avro.Schema.createUnion(record)
    def one(writer: org.apache.avro.Schema) =
      read(source(AvroFormat.Binary, Decoder[Count], Array[Byte](0, 2, 0)).build(writer, record))
    one(union) shouldBe List(Count(1L, ""))
    one(record) shouldBe List(Count(0L, "\u0000"))
  }

  // ---- a record without fields ----

  private val only = Typed.of[Only]

  test("the writer schema gives the right number of empty records") {
    val old = schemaOf(Union, "only")
    only.schema shouldBe schemaOf(Bare, "only")
    write(AvroFormat.Binary, only, only.schema, List(Empty(), Empty())) shouldBe empty
    read(source(AvroFormat.Binary, only.decoder, bytes(s"$Union/only.bin")).build(old, only.schema), limit = 3) shouldBe
      List(Empty(), Empty())
    read(source(AvroFormat.Json, only.decoder, bytes(s"$Union/only.json")).build(old, only.schema), limit = 3) shouldBe
      List(Empty(), Empty())
    for (from <- List("", "external/"); version <- List(Union, Bare)) withClue(s"$from$version: ") {
      val file = bytes(s"$from$version/only.avro")
      read(source(AvroFormat.Data, only.decoder, file).buildWithReaderSchema(only.schema), limit = 3) shouldBe
        List(Empty(), Empty())
    }
  }

  test("the bare schema yields an empty record for ever on the old bytes") {
    read(source(AvroFormat.Binary, only.decoder, bytes(s"$Union/only.bin")).build(only.schema, only.schema), limit = 5) shouldBe
      List.fill(5)(Empty())
  }

  test("a null schema still prepares the decoder of a record without fields, and no other") {
    only.decoder.decode(null) should not be null
    Try(default.event.decoder.decode(null)).failed.get shouldBe a[NullPointerException]
  }
}
