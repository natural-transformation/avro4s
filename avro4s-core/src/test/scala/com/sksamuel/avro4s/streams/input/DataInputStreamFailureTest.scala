package com.sksamuel.avro4s.streams.input

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroRuntimeException, AvroTypeException, Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumWriter, GenericRecord}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{BufferedInputStream, ByteArrayOutputStream}
import java.nio.file.Files
import scala.util.{Failure, Success, Try, Using}

object DataInputStreamFailureTest {
  sealed trait Colour
  case object Red extends Colour
  case object Green extends Colour
  case class Car(id: Int, colour: Colour)
  case class Plate(id: Int)

  val carSchema: Schema = AvroSchema[Car]
  val carDecoder: Decoder[Car] = Decoder[Car]
  val plateDecoder: Decoder[Plate] = Decoder[Plate]
}

/** What the iterators of a data file do after a record that cannot be read. */
class DataInputStreamFailureTest extends AnyFunSuite with Matchers {
  import DataInputStreamFailureTest.*

  private val namespace = carSchema.getNamespace
  private val colours = SchemaBuilder.enumeration("Colour").namespace(namespace).symbols("Red", "Purple", "Green")
  private val written = SchemaBuilder.record("Car").namespace(namespace).fields().requiredInt("id")
    .name("colour").`type`(colours).noDefault().endRecord()

  /** A data file with these colours in each block. The ids count all cars. */
  private def file(blocks: Seq[String]*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[GenericRecord](new GenericDatumWriter[GenericRecord](written))
    writer.create(written, out)
    var id = 0
    for (block <- blocks) {
      for (colour <- block) {
        val record = new GenericData.Record(written)
        record.put("id", id)
        record.put("colour", new GenericData.EnumSymbol(colours, colour))
        writer.append(record)
        id += 1
      }
      writer.sync()
    }
    writer.close()
    out.toByteArray
  }

  // With a reader schema, Avro fails while it reads a Purple car.
  private def resolving(bytes: Array[Byte]) = AvroInputStream.data[Car](using carDecoder).from(bytes).buildWithReaderSchema(carSchema)

  // Without one, Avro reads every car, and the decoder rejects those with these ids.
  private def decoding(bytes: Array[Byte], rejected: Int*) = {
    val decoder = plateDecoder.map(car => if (rejected.contains(car.id)) throw new Avro4sDecodingException("rejected", car) else car)
    AvroInputStream.data[Plate](using decoder).from(bytes).build
  }

  // More than any file here holds, so that an endless iterator fails the test instead of hanging it.
  private def ids(tries: Iterator[Try[Car | Plate]]): List[Option[Int]] = tries.take(50).map(_.toOption.map {
    case car: Car => car.id
    case plate: Plate => plate.id
  }).toList

  test("a record that cannot be read, in the middle of a block") {
    val results = resolving(file(Seq("Red", "Purple", "Green", "Red"))).tryIterator.take(50).toList
    results.head shouldBe Success(Car(0, Red))
    results(1) match {
      case Failure(error) =>
        error shouldBe an[AvroTypeException]
        error.getMessage should include("Purple")
      case other => fail(s"$other")
    }
    results(2).failed.get.asInstanceOf[SkippedDataFileRecordsException].skippedRecords shouldBe 2L
    results should have size 3
  }

  test("a record that cannot be read, at the start of a block") {
    ids(resolving(file(Seq("Red", "Green"), Seq("Purple", "Red"), Seq("Green", "Red"))).tryIterator) shouldBe
      List(Some(0), Some(1), None, None, Some(4), Some(5))
    ids(resolving(file(Seq("Purple"), Seq("Purple"), Seq("Red"))).tryIterator) shouldBe List(None, None, Some(2))
  }

  test("a record that cannot be decoded, anywhere in a block") {
    val bytes = file(Seq.fill(5)("Red"), Seq.fill(2)("Green"))
    val results = decoding(bytes, 0, 2, 4).tryIterator.take(50).toList
    ids(results.iterator) shouldBe List(None, Some(1), None, Some(3), None, Some(5), Some(6))
    for (case Failure(error) <- results) error.getMessage shouldBe "rejected"
  }

  test("a decoder that fails with an exception of Avro does not lose records") {
    val decoder = carDecoder.map(car => if (car.colour == Green) throw new AvroTypeException("no green cars") else car)
    val bytes = file(Seq("Red", "Green", "Red", "Green"), Seq("Red", "Green", "Red"))
    val results = AvroInputStream.data[Car](using decoder).from(bytes).buildWithReaderSchema(carSchema).tryIterator.take(50).toList
    results.map(_.toOption.map(_.id)) shouldBe List(Some(0), None, Some(2), None, Some(4), None, Some(6))
    for (case Failure(error) <- results) error.getMessage shouldBe "no green cars"
  }

  test("a second iterator does not read from a lost position") {
    val stream = resolving(file(Seq("Red", "Purple", "Green")))
    ids(stream.tryIterator) shouldBe List(Some(0), None, None)
    ids(stream.tryIterator) shouldBe Nil
    stream.iterator.hasNext shouldBe false
    intercept[NoSuchElementException](stream.iterator.next())
  }

  test("an iterator that goes on after an exception") {
    def all(stream: AvroInputStream[? <: Car | Plate]) = {
      val cars = stream.iterator
      ids(Iterator.continually(cars).takeWhile(_.hasNext).map(cars => Try(cars.next())))
    }
    all(resolving(file(Seq("Red", "Purple", "Green")))) shouldBe List(Some(0), None, None)
    all(resolving(file(Seq("Purple", "Green"), Seq("Red")))) shouldBe List(None, None, Some(2))
    all(decoding(file(Seq("Red", "Purple", "Green")), 1)) shouldBe List(Some(0), None, Some(2))
  }

  test("a block that cannot be read is one failure, and the end") {
    val bytes = file(Seq("Red", "Green"), Seq("Red"), Seq("Green"))
    // The sync marker at the end of the last block is wrong, or cut off.
    val wrong = bytes.updated(bytes.length - 1, (bytes.last + 1).toByte)
    for ((message, damaged) <- Seq("Invalid sync!" -> wrong, "corrupted or truncated" -> bytes.dropRight(1))) withClue(s"$message: ") {
      def streams = Seq(resolving(damaged), decoding(damaged))
      for (stream <- streams) {
        val results = stream.tryIterator.take(50).toList
        ids(results.iterator) shouldBe List(Some(0), Some(1), Some(2), None)
        results.last.failed.get.getMessage should include(message)
        // Nothing is read after the damage.
        stream.tryIterator.hasNext shouldBe false
        stream.iterator.hasNext shouldBe false
      }
      for (stream <- streams) {
        val cars = stream.iterator
        List.fill(3)(cars.next()) should have size 3
        intercept[AvroRuntimeException](cars.toList).getMessage should include(message)
        cars.hasNext shouldBe false
      }
    }
  }

  test("a file that is cut off, at any byte and from any source") {
    val whole = file(Seq("Red", "Green"), Seq("Red"), Seq("Green", "Red", "Red"))
    // The header and each block end with the same sync marker. After the header and each block, this many cars are complete.
    val marker = whole.takeRight(16)
    val ends = (16 to whole.length).filter(end => whole.slice(end - 16, end).sameElements(marker))
    val complete = ends.zip(Seq(0, 2, 3, 6)).toMap
    ends should have size 4

    val path = Files.createTempFile("cut-off", ".avro")
    val builder = AvroInputStream.data[Plate](using plateDecoder)
    try for (length <- ends.head to whole.length) {
      val bytes = whole.take(length)
      Files.write(path, bytes)
      val cars = List.tabulate(complete(ends.filter(_ <= length).max))(Some(_))
      val expected = if (ends.contains(length)) cars else cars :+ None
      // Functions, because a source opens its file as soon as it is made.
      val sources: Seq[(String, () => AvroInputStream[Plate])] = Seq(
        "bytes" -> (() => builder.from(bytes).build),
        "path" -> (() => builder.from(path).build),
        "stream" -> (() => builder.from(new BufferedInputStream(Files.newInputStream(path))).build))
      for ((name, open) <- sources) withClue(s"$length of ${whole.length} bytes, from $name: ") {
        Using.resource(open())(stream => ids(stream.tryIterator) shouldBe expected)
        // Mostly "corrupted or truncated". Avro has no good error for a block that ends after its first number.
        if (expected.contains(None)) intercept[RuntimeException](Using.resource(open())(_.iterator.toList))
      }
    } finally Files.delete(path)
  }

  test("bytes that are not records") {
    val bytes = file(Seq.fill(20)("Red"), Seq.fill(20)("Green"))
    val start = bytes.indexOfSlice(Seq[Byte](0, 0, 2, 0, 4, 0)) // the first three cars of the first block
    start should be > 0
    // Every byte of the first cars, replaced by one that is no valid symbol.
    for (i <- start until start + 6) withClue(s"byte $i: ") {
      val results = ids(decoding(bytes.updated(i, 127.toByte)).tryIterator)
      results.size should be < 50
    }
  }
}
