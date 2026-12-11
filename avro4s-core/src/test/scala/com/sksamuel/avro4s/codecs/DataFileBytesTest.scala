package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroDataOutputStream, AvroInputStream, AvroInputStreamBuilderWithSource, AvroOutputStream, AvroSchema, Decoder, Encoder}
import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.file.CodecFactory
import org.apache.avro.io.EncoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import scala.util.Success

object DataFileBytesTest {
  final case class Row(id: Int, text: String)
  val rowSchema: Schema = AvroSchema[Row]
  val rowEncoder: Encoder[Row] = Encoder[Row]
  val rowDecoder: Decoder[Row] = Decoder[Row]
}

/** Container files in memory that are cut off or corrupt. Nothing may get lost without an error. */
class DataFileBytesTest extends AnyFunSuite with Matchers {
  import DataFileBytesTest.*

  /** A container file with two blocks of two rows each. */
  private val file: Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val stream = AvroDataOutputStream[Row](rowSchema, out, CodecFactory.nullCodec())(using rowEncoder)
    List(Row(1, "a"), Row(2, "b")).foreach(stream.write)
    stream.writer.sync()
    List(Row(3, "c"), Row(4, "d" * 60)).foreach(stream.write)
    stream.close()
    out.toByteArray
  }

  private val builder = AvroInputStream.data[Row](using rowDecoder)

  /** All the ways to read a container file from memory. */
  private def sources(bytes: Array[Byte]): List[(String, AvroInputStreamBuilderWithSource[Row])] = List(
    "an array" -> builder.from(bytes),
    "a ByteBuffer" -> builder.from(ByteBuffer.wrap(bytes)),
    "an InputStream" -> builder.from(new ByteArrayInputStream(bytes)))

  private def failure(read: => Any): String = {
    val error = intercept[AvroRuntimeException](read)
    error.getMessage
  }

  test("a whole file") {
    for ((name, source) <- sources(file)) withClue(s"$name: ") {
      source.build.iterator.map(_.id).toList shouldBe List(1, 2, 3, 4)
    }
  }

  test("a file that is cut off inside a block fails instead of ending early") {
    val cut = file.dropRight(20)
    for ((name, source) <- sources(cut)) withClue(s"$name: ") {
      failure(source.build.iterator.toList) should include("corrupted or truncated")
    }
    for ((name, source) <- sources(cut)) withClue(s"$name, with schemas: ") {
      failure(source.build(rowSchema, rowSchema).iterator.toList) should include("corrupted or truncated")
    }
    // The rows of the block before are read first.
    for ((name, source) <- sources(cut)) withClue(s"$name, with tryIterator: ") {
      val rows = source.build.tryIterator
      List(rows.next(), rows.next()).map(_.map(_.id)) shouldBe List(Success(1), Success(2))
      rows.hasNext shouldBe true
      rows.next().failed.get.getMessage should include("corrupted or truncated")
      rows.hasNext shouldBe false
    }
  }

  test("a block size that is far too large fails before Avro allocates that many bytes") {
    val threads = ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
    assume(threads.isThreadAllocatedMemorySupported)
    // The header of a file ends with the sync marker, and so does the whole file.
    val header = file.take(file.indexOfSlice(file.takeRight(16)) + 16)
    val block = new ByteArrayOutputStream()
    val encoder = EncoderFactory.get().directBinaryEncoder(block, null)
    encoder.writeLong(1)           // the number of rows
    encoder.writeLong(100_000_000) // the size of the block in bytes
    for ((name, source) <- sources(header ++ block.toByteArray ++ file.takeRight(100))) withClue(s"$name: ") {
      val before = threads.getCurrentThreadAllocatedBytes
      failure(source.build.iterator.toList) should include("corrupted or truncated")
      threads.getCurrentThreadAllocatedBytes - before should be < 10_000_000L
    }
  }
}
