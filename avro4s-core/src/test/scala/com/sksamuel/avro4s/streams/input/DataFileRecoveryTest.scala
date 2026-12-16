package com.sksamuel.avro4s.streams.input

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.*
import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.file.{CodecFactory, DataFileWriter}
import org.apache.avro.generic.{GenericDatumReader, GenericDatumWriter, GenericRecord}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, FilterInputStream}
import java.nio.ByteBuffer
import scala.util.{Success, Using}

object DataFileRecoveryTest {
  case class Row(text: String)
  val schema: Schema = AvroSchema[Row]
  val decoder: Decoder[Row] = Decoder[Row]
}

class DataFileRecoveryTest extends AnyFunSuite with Matchers {
  import DataFileRecoveryTest.*

  private def row(text: String): Array[Byte] = binaryOf(schema, recordOf(schema, "text" -> text))
  private def file(codec: CodecFactory, blocks: Seq[Array[Byte]]*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[GenericRecord](new GenericDatumWriter[GenericRecord](schema))
    writer.setCodec(codec).create(schema, out)
    blocks.foreach { block =>
      block.foreach(bytes => writer.appendEncoded(ByteBuffer.wrap(bytes)))
      writer.sync()
    }
    writer.close()
    out.toByteArray
  }

  private def read(bytes: Array[Byte], resolving: Boolean = false): AvroInputStream[Row] = {
    val source = AvroInputStream.data[Row](using decoder).from(bytes)
    if (!resolving) source.build
    else {
      val readerSchema = new Schema.Parser().parse(schema.toString)
      readerSchema.addProp("force-resolution", "true")
      source.buildWithReaderSchema(readerSchema)
    }
  }

  test("a damaged first, middle or last record recovers at the next block with a skipped-count notice") {
    for (codec <- List(CodecFactory.nullCodec(), CodecFactory.deflateCodec(6));
         resolving <- List(false, true); failed <- 0 to 2) {
      val first = Seq(row("a"), row("b"), row("c")).updated(failed, Array[Byte](1)) // negative string length
      Using.resource(read(file(codec, first, Seq(row("next"))), resolving)) { stream =>
        val results = stream.tryIterator.take(10).toList
        results.take(failed) shouldBe Seq("a", "b", "c").take(failed).map(s => Success(Row(s)))
        results(failed).isFailure shouldBe true
        val skipped = 2 - failed
        if (skipped > 0)
          results(failed + 1).failed.get.asInstanceOf[SkippedDataFileRecordsException].skippedRecords shouldBe skipped.toLong
        results.last shouldBe Success(Row("next"))
        results.size shouldBe failed + 2 + (if (skipped > 0) 1 else 0)
        stream.iterator.hasNext shouldBe false
      }
    }
  }

  test("iterator views share a single pending skipped-record notice") {
    Using.resource(read(file(CodecFactory.nullCodec(), Seq(row("a"), Array[Byte](1), row("c")), Seq(row("next"))))) { stream =>
      stream.iterator.next() shouldBe Row("a")
      stream.tryIterator.next().isFailure shouldBe true
      List.fill(3)(stream.iterator.hasNext) shouldBe List(true, true, true)
      intercept[SkippedDataFileRecordsException](stream.iterator.next()).skippedRecords shouldBe 1L
      stream.tryIterator.next() shouldBe Success(Row("next"))
      stream.tryIterator.hasNext shouldBe false
    }
  }

  test("a truncated block size never replays the previous block, even with the same record count") {
    val expected = List("1", "2", "3", "4").map(value => Success(Row(value)))
    for (codec <- List(CodecFactory.nullCodec(), CodecFactory.deflateCodec(6))) {
      val prefix = file(codec, Seq(row("1"), row("2")), Seq(row("3"), row("4")))
      // A third block with count 2 or 3, followed by no size or a size without its final byte.
      for (inspect <- List(false, true); count <- List(2, 3); partial <- List(false, true)) {
        val header = Array((2 * count).toByte) ++ (if (partial) Array(0x80.toByte) else Array.emptyByteArray)
        val source = new ByteArrayInputStream(prefix ++ header)
        withClue(s"inspect=$inspect, count=$count, partial=$partial: ") {
          Using.resource(new AvroDataInputStream[Row](source, None, None, inspect)(using decoder)) { in =>
            val results = in.tryIterator.take(8).toList
            results.take(4) shouldBe expected
            results.drop(4) should have size 1
            val failure = results.last.failed.get
            failure shouldBe an[AvroRuntimeException]
            failure.getMessage should include("truncated inside a block header")
            in.iterator.hasNext shouldBe false
            in.tryIterator.hasNext shouldBe false
          }
        }
      }
    }
  }

  test("identical consecutive blocks remain distinct, including after a damaged block") {
    val repeated = Seq(row("same"), row("same"))
    for (codec <- List(CodecFactory.nullCodec(), CodecFactory.deflateCodec(6)); inspect <- List(false, true)) {
      val large = "x" * 2048
      val bytes = file(codec, Seq(row(large)), repeated, Seq(Array[Byte](1), row("lost")), repeated, repeated)
      Using.resource(new AvroDataInputStream[Row](new ByteArrayInputStream(bytes), None, None, inspect)(using decoder)) { in =>
        val results = in.tryIterator.take(12).toList
        results.take(3) shouldBe List(large, "same", "same").map(s => Success(Row(s)))
        results(3).isFailure shouldBe true
        results(4).failed.get.asInstanceOf[SkippedDataFileRecordsException].skippedRecords shouldBe 1L
        results.drop(5) shouldBe List.fill(4)(Success(Row("same")))
        in.iterator.hasNext shouldBe false
      }
    }
  }

  test("a truncated size after a skipped-record notice throws once and ends both iterator views") {
    val damaged = Seq(row("kept"), Array[Byte](1), row("lost"))
    // Same count as the damaged block, followed by an unfinished size.
    val bytes = file(CodecFactory.nullCodec(), damaged) ++ Array[Byte](6, 0x80.toByte)
    val reader = new Schema.Parser().parse(schema.toString)
    reader.addProp("force-resolution", "true")
    for (inspect <- List(false, true)) {
      val source = new FilterInputStream(new ByteArrayInputStream(bytes)) {}
      Using.resource(new AvroDataInputStream[Row](source, None, Some(reader), inspect)(using decoder)) { in =>
        in.iterator.next() shouldBe Row("kept")
        in.tryIterator.next().isFailure shouldBe true
        intercept[SkippedDataFileRecordsException](in.iterator.next()).skippedRecords shouldBe 1L
        in.iterator.hasNext shouldBe true
        in.tryIterator.hasNext shouldBe true
        intercept[AvroRuntimeException](in.iterator.next()).getMessage should include("truncated inside a block header")
        in.tryIterator.hasNext shouldBe false
        in.iterator.hasNext shouldBe false
      }
    }
  }

  test("a partial count is detectable with framing inspection, while complete boundaries are EOF") {
    val bytes = file(CodecFactory.nullCodec(), Seq(row("first")), Seq.fill(70)(row("x")))
    val marker = bytes.takeRight(16)
    val boundaries = (16 to bytes.length).filter(end => bytes.slice(end - 16, end).sameElements(marker))
    boundaries should have size 3
    val secondBlock = boundaries(1)
    (bytes(secondBlock) & 0x80) shouldBe 0x80
    for (length <- Seq(boundaries.head, secondBlock, secondBlock + 1, bytes.length);
         buffered <- List(false, true); inspect <- List(true, false)) {
      val cut = bytes.take(length)
      // A wrapper hides ByteArrayInputStream's known remaining length.
      val source = if (buffered) new FilterInputStream(new ByteArrayInputStream(cut)) {} else new ByteArrayInputStream(cut)
      Using.resource(new AvroDataInputStream[Row](source, None, None, inspect)(using decoder)) { stream =>
        val results = stream.tryIterator.take(100).toList
        if (length == secondBlock + 1 && inspect) {
          results.head shouldBe Success(Row("first"))
          results.last.failed.get.getMessage should include("corrupted or truncated")
          results should have size 2
        } else results.map(_.get).size shouldBe (if (length == boundaries.head) 0 else if (length <= secondBlock + 1) 1 else 71)
        stream.tryIterator.hasNext shouldBe false
      }
    }
  }

  test("framing inspection is available on pinned Avro and its fallback keeps ordinary files readable") {
    val bytes = file(CodecFactory.nullCodec(), Seq(row("a")), Seq(row("next")))
    for (enabled <- List(false, true)) {
      Using.resource(new CheckedDataFileStream[Any](new ByteArrayInputStream(bytes),
        new GenericDatumReader[Any](), inspectFraming = enabled)) { reader =>
        reader.checksFraming shouldBe enabled
        var count = 0L
        while (reader.hasNext) {
          reader.nextBlock()
          count += reader.getBlockCount
        }
        count shouldBe 2L
      }
    }
  }

  test("missing or application manifests retain partial count detection, while a different Avro version uses the fallback") {
    val complete = file(CodecFactory.nullCodec(), Seq(row("first")))
    val cut = complete ++ Array[Byte](0x80.toByte)
    val manifests = List((null, null, true), ("Apache Avro", "", true),
      ("Apache Avro", "1.12.2", true), ("Apache Avro", "1.13.0", false),
      ("application", "0.1.0", true), ("application", "1.13.0", true))
    for ((title, version, inspect) <- manifests; bytes <- List(complete, cut)) {
      val access = CheckedDataFileStream.accessFor(title, version)
      Using.resource(new CheckedDataFileStream[Any](new ByteArrayInputStream(bytes),
        new GenericDatumReader[Any](), access)) { reader =>
        reader.hasNext shouldBe true
        reader.nextBlock()
        reader.getBlockCount shouldBe 1L
        if ((bytes eq cut) && inspect)
          intercept[AvroRuntimeException](reader.hasNext).getMessage should include("corrupted or truncated")
        else reader.hasNext shouldBe false
      }
    }
  }

  test("an empty block is skipped but cannot hide a following truncated count") {
    val bytes = file(CodecFactory.nullCodec(), Seq(row("next")))
    val marker = bytes.takeRight(16)
    val headerEnd = bytes.indexOfSlice(marker) + 16
    val emptyBlock = Array[Byte](0, 0) ++ marker
    val prefix = bytes.take(headerEnd) ++ emptyBlock
    Using.resource(read(prefix ++ bytes.drop(headerEnd)))(_.iterator.toList shouldBe List(Row("next")))
    Using.resource(read(prefix ++ Array[Byte](0x80.toByte))) { stream =>
      val results = stream.tryIterator.take(10).toList
      results should have size 1
      results.head.failed.get.getMessage should include("corrupted or truncated")
    }
  }

  test("the public-API fallback cannot identify an incomplete count and does not invent an EOF error") {
    val bytes = file(CodecFactory.nullCodec()) ++ Array[Byte](0x80.toByte)
    Using.resource(new AvroDataInputStream[Row](new ByteArrayInputStream(bytes), None, None,
      inspectFraming = false)(using decoder)) { stream =>
      stream.tryIterator.hasNext shouldBe false
    }
    Using.resource(read(bytes)) { stream =>
      stream.tryIterator.next().failed.get.getMessage should include("corrupted or truncated")
    }
  }

  test("surplus bytes report an error after the last declared record and preserve the next block") {
    val bytes = file(CodecFactory.nullCodec(), Seq(row("a") ++ row("extra")), Seq(row("next")))
    Using.resource(read(bytes)) { stream =>
      val results = stream.tryIterator.take(10).toList
      results.head shouldBe Success(Row("a"))
      results(1).failed.get.getMessage should include("Block read partially")
      results.last shouldBe Success(Row("next"))
      results should have size 3
    }
  }
}
