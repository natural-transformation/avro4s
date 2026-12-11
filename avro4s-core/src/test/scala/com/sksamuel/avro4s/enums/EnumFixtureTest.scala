package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.enums.EnumFixtures.*
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.util.Try

/**
  * Both enum mappings on files that this code did not write: files from fastavro, and files from a
  * released version of avro4s. The expected values come from those two as well.
  */
class EnumFixtureTest extends AnyFunSuite with Matchers {

  private val files = external ++ released

  /** Each record on its own, as the released version did it for read-by-released.txt. */
  private def read(file: String, decoder: Decoder[Shirt]): Seq[String] = {
    val (schema, records) = plainRecords(bytes(s"$file.avro"))
    records.map(record => Try(decoder.decode(schema)(record)).fold(_ => "error", _.line))
  }

  private def stream(file: String, decoder: Decoder[Shirt]): Seq[String] = {
    given Decoder[Shirt] = decoder
    val in = AvroInputStream.data[Shirt].from(bytes(s"$file.avro")).build
    try in.tryIterator.map(_.fold(_ => "error", _.line)).toList finally in.close()
  }

  private def write(builder: AvroOutputStreamBuilder[Shirt], shirts: Seq[Shirt]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val stream = builder.to(out).build()
    stream.write(shirts)
    stream.close()
    out.toByteArray
  }

  // The symbols that the classes have. All fields of a line but the first, "none" and the keys are symbols.
  private val known = Set("Small", "Medium", "Large", "Red", "Green", "Blue", "warm", "cool")

  private def isKnown(line: String): Boolean =
    line.split("[ ,]").tail.map(_.split("=").last).filterNot(symbol => symbol.isEmpty || symbol == "none").forall(known)

  test("the fixtures are what they say") {
    AvroSchema[Shirt] shouldBe schemaOf("derived")
    for (file <- files) withClue(s"$file: ") {
      val (written, records) = plainRecords(bytes(s"$file.avro"))
      written shouldBe schemaOf(file.split("/").last)
      // Two implementations of Avro find the same symbols in it.
      records.map(line) shouldBe stored(file)
    }
    stored.keySet shouldBe files.toSet
    readByReleased.keySet shouldBe files.toSet
  }

  // ---- the codecs of 5.x stay as they are ----

  for (file <- files) test(s"the derived codecs read $file as the released version reads it") {
    read(file, Derived.decoder) shouldBe readByReleased(file)
    read(file, LegacyPositional.decoder) shouldBe readByReleased(file)
    stream(file, Derived.decoder) shouldBe readByReleased(file)
    stream(file, LegacyPositional.decoder) shouldBe readByReleased(file)
  }

  test("the derived codecs read back what the released version wrote, whatever the schema") {
    for (file <- released) withClue(s"$file: ")(read(file, Derived.decoder) shouldBe Shirt.all.map(_.line))
  }

  for (file <- released) test(s"the derived codecs write the bytes of $file") {
    val variant = schemaOf(file.split("/").last)
    for (encoder <- Seq(Derived.encoder, LegacyPositional.encoder))
      write(AvroOutputStream.binary(variant, encoder), Shirt.all) shouldBe bytes(s"$file.bin")
  }

  test("the derived codecs write the JSON of the released version") {
    write(AvroOutputStream.json(schemaOf("reordered"), Derived.encoder), Shirt.all) shouldBe bytes("released/reordered.json")
  }

  test("the derived codecs read binary and JSON streams of the released version") {
    given Decoder[Shirt] = Derived.decoder
    val reordered = schemaOf("reordered")
    AvroInputStream.binary[Shirt].from(bytes("released/reordered.bin")).build(reordered, reordered).iterator.toList shouldBe Shirt.all
    AvroInputStream.json[Shirt].from(bytes("released/reordered.json")).build(reordered, reordered).iterator.toList shouldBe Shirt.all
  }

  test("by position, a file with its symbols in another order is read as other values, without an error") {
    val file = "external/reordered"
    read(file, Derived.decoder) should not contain "error"
    read(file, Derived.decoder).zip(stored(file)).count(_ == _) shouldBe 0
  }

  // ---- by name ----

  for (file <- files if !file.endsWith("renamed")) test(s"by name, $file is read as it is stored, and an unknown symbol is an error") {
    val expected = stored(file).map(line => if (isKnown(line)) line else "error")
    read(file, ByName.decoder) shouldBe expected
    stream(file, ByName.decoder) shouldBe expected
  }

  for (file <- Seq("external/renamed", "released/renamed")) test(s"by name, $file has no symbol that fits") {
    val error = intercept[Avro4sConfigurationException](ByName.decoder.decode(schemaOf("renamed")))
    error.getMessage should include("SMALL")
    read(file, ByName.decoder).distinct shouldBe Seq("error")
  }

  test("by name, files with only known symbols are read without an error") {
    for (file <- Seq("derived", "reordered", "shrunk")) read(s"external/$file", ByName.decoder) should not contain "error"
    read("external/grown", ByName.decoder).count(_ != "error") shouldBe 2
  }

  test("by name, a file that the released version wrote with a reordered schema shows its wrong symbols") {
    read("released/reordered", ByName.decoder).zip(Shirt.all.map(_.line)).count(_ == _) shouldBe 0
    read("released/reordered", ByName.decoder) shouldBe stored("released/reordered")
  }

  test("by name, binary and JSON streams from fastavro") {
    given Decoder[Shirt] = ByName.decoder
    val reordered = schemaOf("reordered")
    val expected = stored("external/reordered")
    AvroInputStream.binary[Shirt].from(bytes("external/reordered.bin")).build(reordered, reordered).iterator.map(_.line).toList shouldBe expected
    AvroInputStream.json[Shirt].from(bytes("external/reordered.json")).build(reordered, reordered).iterator.map(_.line).toList shouldBe expected
    // Also with a reader schema, where Avro matches the symbols.
    AvroInputStream.binary[Shirt].from(bytes("external/reordered.bin")).build(reordered, schemaOf("derived")).iterator.map(_.line).toList shouldBe expected
    AvroInputStream.data[Shirt].from(bytes("external/reordered.avro")).buildWithReaderSchema(schemaOf("derived")).iterator.map(_.line).toList shouldBe expected
  }

  for (variant <- Seq("derived", "reordered")) test(s"by name, plain Avro finds the right symbols in a file with the schema $variant") {
    val (_, records) = plainRecords(write(AvroOutputStream.data(schemaOf(variant), ByName.encoder), Shirt.all))
    records.map(line) shouldBe Shirt.all.map(_.line)
  }

  test("by name, the derived schema gives the same bytes as by position") {
    write(AvroOutputStream.binary(schemaOf("derived"), ByName.encoder), Shirt.all) shouldBe bytes("released/derived.bin")
  }

  // ---- from one to the other ----

  test("a file of a released version is read by position, and written again by name") {
    val shirts = {
      given Decoder[Shirt] = LegacyPositional.decoder
      AvroInputStream.data[Shirt].from(bytes("released/reordered.avro")).build.iterator.toList
    }
    val rewritten = write(AvroOutputStream.data(schemaOf("reordered"), ByName.encoder), shirts)
    plainRecords(rewritten)._2.map(line) shouldBe Shirt.all.map(_.line)
    given Decoder[Shirt] = ByName.decoder
    AvroInputStream.data[Shirt].from(rewritten).build.iterator.toList shouldBe Shirt.all
  }
}
