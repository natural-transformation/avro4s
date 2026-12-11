package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericDatumWriter, GenericRecord}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

object DirectDecodeUserCodeTest {
  val ids = new AtomicInteger

  case class Row(text: String, id: Int = DirectDecodeUserCodeTest.ids.incrementAndGet())

  /** Its companion has its own fromProduct, so the mirror that the compiler makes is not used. */
  case class Sheet(id: Int = DirectDecodeUserCodeTest.ids.incrementAndGet(), rows: List[Row])
  object Sheet {
    def fromProduct(p: Product): Sheet = new Sheet(p.productElement(0).asInstanceOf[Int], p.productElement(1).asInstanceOf[List[Row]])
  }

  // The first call fails.
  var calls = 0
  def next(): Int = { calls += 1; if (calls == 1) sys.error("the first default") else calls }
  case class Numbered(name: String, id: Int = DirectDecodeUserCodeTest.next())

  // A default that fails with an error that is not NonFatal, before anything of the record is read.
  case class Broken(host: String = throw new LinkageError("no host"), id: Int, name: String)
  case class Guarded(id: Code = Code(0), name: String)
  case class Code(value: Int)
  // Its constructor fails with such an error.
  case class Strict(n: Int) { if (n == 2) throw new LinkageError("two") }

  val sheetDecoder: Decoder[Sheet] = Decoder[Sheet]
  val brokenDecoder: Decoder[Broken] = Decoder[Broken]
}

/** When the code of a user runs (defaults and decoders), and what happens when it fails badly. */
class DirectDecodeUserCodeTest extends AnyFunSuite with Matchers {
  import DirectDecodeUserCodeTest.*
  import DirectDecodeSupport.*

  test("a class with a hand-written mirror: defaults run in the order of the class") {
    sheetDecoder.asInstanceOf[decoders.RecordDecoder[?]].constructsThroughMirror shouldBe false
    val row = SchemaBuilder.record("Row").fields().requiredString("text").endRecord()
    val schema = SchemaBuilder.record("Sheet").fields().name("rows").`type`(Schema.createArray(row)).noDefault().requiredInt("extra").endRecord()
    val bytes = binaryOf(schema, recordOf(schema, "rows" -> java.util.List.of(recordOf(row, "text" -> "a"), recordOf(row, "text" -> "b")), "extra" -> 1))
    for (read <- Seq[(Decoder[Sheet], Schema, Array[Byte]) => Sheet](generic, direct)) {
      val before = ids.get
      read(sheetDecoder, schema, bytes) shouldBe Sheet(before + 1, List(Row("a", before + 2), Row("b", before + 3)))
    }
  }

  test("the default of a missing field that fails is not asked again for the same record") {
    val schema = SchemaBuilder.record("Numbered").fields().requiredString("name").endRecord()
    val bytes = binaryOf(schema, recordOf(schema, "name" -> "a"))
    for (read <- Seq[(Decoder[Numbered], Schema, Array[Byte]) => Numbered](generic, direct)) {
      calls = 0
      intercept[RuntimeException](read(Decoder[Numbered], schema, bytes)).getMessage shouldBe "the first default"
      calls shouldBe 1
    }
  }

  // ---- errors that are not NonFatal ----

  private val brokenSchema = SchemaBuilder.record("Broken").fields().requiredInt("id").requiredString("name").endRecord()
  private val brokenRecords = (1 to 3).map(id => recordOf(brokenSchema, "id" -> id, "name" -> "x"))

  /** The values and the messages of the errors. It stops after ten, in case the end never comes. */
  private def all[T](values: Iterator[T]): List[Any] = {
    // Some streams decode in hasNext, and some in next.
    def step(): Option[Any] = try Option.when(values.hasNext)(values.next()) catch { case error: Throwable => Some(error.getMessage) }
    Iterator.continually(step()).takeWhile(_.isDefined).take(10).flatten.toList
  }

  test("a fatal error in user code fails one record of a binary stream, and the records after it are read") {
    all(AvroInputStream.binary[Broken](using brokenDecoder).from(binaryOf(brokenSchema, brokenRecords*)).build(brokenSchema, brokenSchema).iterator) shouldBe
      List("no host", "no host", "no host")
    val schema = SchemaBuilder.record("Guarded").fields().requiredInt("id").requiredString("name").endRecord()
    given Decoder[Code] = Decoder[Int].map(value => if (value == 2) throw new LinkageError("two") else Code(value))
    val records = (1 to 3).map(id => recordOf(schema, "id" -> id, "name" -> "x"))
    // The default of the field does not hide it.
    all(AvroInputStream.binary[Guarded].from(binaryOf(schema, records*)).build(schema, schema).iterator) shouldBe
      List(Guarded(Code(1), "x"), "two", Guarded(Code(3), "x"))
  }

  test("a fatal error in a constructor: the fields that the class does not have are read all the same") {
    val schema = SchemaBuilder.record("Strict").fields().requiredInt("n").requiredString("gone").endRecord()
    val records = (1 to 3).map(n => recordOf(schema, "n" -> n, "gone" -> "text"))
    all(AvroInputStream.binary[Strict].from(binaryOf(schema, records*)).build(schema, schema).iterator) shouldBe
      List(Strict(1), "two", Strict(3))
  }

  test("a fatal error in user code fails one record of a data file, and the records after it are read") {
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[GenericRecord](new GenericDatumWriter[GenericRecord](brokenSchema)).create(brokenSchema, out)
    brokenRecords.foreach(writer.append)
    writer.close()
    val builder = AvroInputStream.data[Broken](using brokenDecoder)
    for (stream <- Seq(builder.from(out.toByteArray).build, builder.from(out.toByteArray).buildWithReaderSchema(brokenSchema)))
      all(stream.iterator) shouldBe List("no host", "no host", "no host")
  }
}
