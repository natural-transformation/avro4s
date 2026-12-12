package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericDatumWriter, GenericRecord}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import scala.util.Success

object DataFileIteratorTest {
  case class Row(n: Int)
  val rowSchema: Schema = AvroSchema[Row]
  val rowDecoder: Decoder[Row] = Decoder[Row]

  /** Its companion has its own fromProduct, so the mirror that the compiler makes is not used. */
  case class Own(a: String, n: Int)
  object Own {
    def fromProduct(p: Product): Own = new Own(p.productElement(0).asInstanceOf[String], p.productElement(1).asInstanceOf[Int])
  }
  val ownDecoder: Decoder[Own] = Decoder[Own]
}

/** The iterators of a data file, in the situations that DataInputStreamFailureTest does not have. */
class DataFileIteratorTest extends AnyFunSuite with Matchers {
  import DataFileIteratorTest.*
  import DirectDecodeSupport.*

  /** A file with the rows 1 to n, and bytes after it. */
  private def file(n: Int, after: Array[Byte] = Array.empty): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[GenericRecord](new GenericDatumWriter[GenericRecord](rowSchema)).create(rowSchema, out)
    (1 to n).foreach(i => writer.append(recordOf(rowSchema, "n" -> i)))
    writer.close()
    out.toByteArray ++ after
  }

  /** A file with these blocks of records, which need not be valid. */
  private def blocks(schema: Schema)(blocks: Seq[Array[Byte]]*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[GenericRecord](new GenericDatumWriter[GenericRecord](schema)).create(schema, out)
    for (block <- blocks) { block.foreach(bytes => writer.appendEncoded(ByteBuffer.wrap(bytes))); writer.sync() }
    writer.close()
    out.toByteArray
  }

  private def read(bytes: Array[Byte], decoder: Decoder[Row] = rowDecoder): AvroInputStream[Row] =
    AvroInputStream.data[Row](using decoder).from(bytes).build

  /** The values and the errors. It stops after ten, in case the end never comes. */
  private def all[T](values: Iterator[T]): List[Any] = {
    def step(): Option[Any] = try Option.when(values.hasNext)(values.next()) catch { case error: Throwable => Some(error) }
    Iterator.continually(step()).takeWhile(_.isDefined).take(10).flatten.toList
  }

  test("after the end, tryIterator throws and does not give a failure") {
    val rows = read(file(2)).tryIterator
    rows.toList should have size 2
    intercept[NoSuchElementException](rows.next())
  }

  test("hasNext can be asked more than once for a block that cannot be read") {
    // A block without records, and with a size that is not valid.
    val rows = read(file(2, rawBytes { out => out.writeLong(0); out.writeLong(-1) })).tryIterator
    List(rows.next(), rows.next()) shouldBe List(Success(Row(1)), Success(Row(2)))
    List.fill(3)(rows.hasNext) shouldBe List(true, true, true)
    rows.next().isFailure shouldBe true
    rows.hasNext shouldBe false
  }

  test("next without hasNext, on a file that is cut off") {
    val rows = read(file(2).dropRight(1)).iterator
    intercept[Exception](rows.next()).getMessage should include("corrupted or truncated")
    intercept[NoSuchElementException](rows.next())
  }

  test("hasNext decodes the next value, once") {
    var decoded = 0
    val rows = read(file(2), rowDecoder.map { row => decoded += 1; row })
    List.fill(3)(rows.iterator.hasNext) shouldBe List(true, true, true)
    decoded shouldBe 1
    // All iterators of a stream share the value that one of them looked at.
    rows.tryIterator.next() shouldBe Success(Row(1))
    decoded shouldBe 1
    rows.iterator.toList shouldBe List(Row(2))
    decoded shouldBe 2
  }

  test("a fatal error is thrown, and not wrapped") {
    val rows = read(file(3), rowDecoder.map(row => if (row.n == 2) throw new LinkageError("fatal") else row)).tryIterator
    rows.next() shouldBe Success(Row(1))
    intercept[LinkageError](rows.next()).getMessage shouldBe "fatal"
    rows.next() shouldBe Success(Row(3))
  }

  test("a decoder that cannot be prepared, with any error, is one error for each record") {
    for (error <- Seq[Throwable](new IllegalStateException("no"), new NoClassDefFoundError("no"), new StackOverflowError("no"))) withClue(s"$error: ") {
      val decoder = new Decoder[Row] { override def decode(schema: Schema): Any => Row = throw error }
      val rows = read(file(3), decoder).iterator
      all(rows) shouldBe List.fill(3)(error)
    }
  }

  test("a value that next has given is not kept") {
    val rows = read(file(2)).iterator
    val first = new WeakReference(rows.next())
    Iterator.continually { System.gc(); Thread.sleep(10); first.get }.take(100).find(_ == null) shouldBe Some(null)
    rows.next() shouldBe Row(2)
  }

  test("a fatal error of the source is thrown by hasNext, and not wrapped") {
    val row = binaryOf(rowSchema, recordOf(rowSchema, "n" -> 1))
    var broken = false
    // More than Avro reads ahead.
    val source = new ByteArrayInputStream(blocks(rowSchema)(Seq.fill(2)(Seq.fill(20000)(row))*)) {
      override def read(to: Array[Byte], from: Int, length: Int): Int =
        if (broken) throw new LinkageError("source") else super.read(to, from, length)
    }
    val rows = AvroInputStream.data[Row](using rowDecoder).from(source).build.tryIterator
    broken = true
    intercept[LinkageError](rows.hasNext).getMessage shouldBe "source"
  }

  test("a fatal error of a custom reader is one error, and the block is not skipped") {
    val error = new LinkageError("reader")
    var calls = 0
    val decoder = new Decoder[Row] {
      override def decode(schema: Schema): Any => Row = rowDecoder.decode(schema)
      override def directReader(schema: Schema): DirectReader[Row] = {
        val reader = rowDecoder.directReader(schema)
        // It fails before it reads anything, against the contract.
        in => { calls += 1; if (calls == 2) throw error else reader.read(in) }
      }
    }
    all(read(file(3), decoder).iterator) shouldBe List(Row(1), error, Row(2), Row(3))
  }

  test("a class with a hand-written mirror: a corrupt record is an error, and the next block is read") {
    ownDecoder.asInstanceOf[decoders.RecordDecoder[?]].constructsThroughMirror shouldBe false
    val schema = SchemaBuilder.record("Own").fields().requiredString("a").requiredInt("n").endRecord()
    def own(a: String, n: Int) = binaryOf(schema, recordOf(schema, "a" -> a, "n" -> n))
    // The text of the first record has the length -1. The bytes after it could be read as a record.
    val corrupt = 1.toByte +: own("x", 1)
    val values = all(AvroInputStream.data[Own](using ownDecoder).from(blocks(schema)(Seq(corrupt, own("y", 2)), Seq(own("z", 3)))).build.iterator)
    values.head.toString should include("Length is negative")
    values(1).asInstanceOf[SkippedDataFileRecordsException].skippedRecords shouldBe 1L
    values.drop(2) shouldBe List(Own("z", 3))
  }
}
