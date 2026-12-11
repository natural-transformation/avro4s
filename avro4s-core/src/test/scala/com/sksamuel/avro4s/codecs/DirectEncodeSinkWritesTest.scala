package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroOutputStream, Encoder}
import org.apache.avro.SchemaBuilder
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.io.EncoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayOutputStream, OutputStream}

/**
  * A binary stream to a file or a socket may have no buffer below Avro's own encoder. Every
  * write that leaves the encoder is then a system call, so the encoder must keep collecting
  * the records of a stream.
  */
class DirectEncodeSinkWritesTest extends AnyFunSuite with Matchers {

  /** Counts the write calls and keeps the bytes. */
  private final class CountingSink extends OutputStream {
    val bytes = new ByteArrayOutputStream()
    var calls = 0
    override def write(b: Int): Unit = {
      calls += 1
      bytes.write(b)
    }
    override def write(b: Array[Byte], offset: Int, length: Int): Unit = {
      calls += 1
      bytes.write(b, offset, length)
    }
  }

  private val schema = SchemaBuilder.builder.bytesType

  /** Writes 200 records of `size` bytes to a binary stream: the sink, and a plain check of what it holds. */
  private def write(size: Int): CountingSink = {
    // Two of the bytes are the length of the byte array.
    val payload = Array.tabulate[Byte](size - 2)(_.toByte)
    val sink = new CountingSink
    val stream = AvroOutputStream.binary[Array[Byte]](schema, Encoder[Array[Byte]]).to(sink).build()
    (1 to 200).foreach(_ => stream.write(payload))
    stream.close()
    val record = DirectEncodeFixtures.genericBytes(Encoder[Array[Byte]], schema, payload)
    record.length shouldBe size
    sink.bytes.toByteArray shouldBe Array.fill(200)(record).flatten
    sink
  }

  test("records that fit into the encoder's buffer of 2048 bytes are collected there") {
    // Avro's encoder is free to flush a little early, so each write holds at least 1536 bytes.
    for (size <- Seq(100, 512, 513, 522, 782, 1024, 1025, 1303, 1536, 1537, 2047, 2048)) withClue(s"records of $size bytes: ") {
      write(size).calls should be <= (200 * size / 1536 + 1)
    }
  }

  test("a record with a long string takes about as many writes as on the generic path") {
    val strings = SchemaBuilder.array.items.stringType
    for (before <- Seq(10, 1000, 1500, 3000); long <- Seq(130, 200, 600, 1500, 3000); after <- Seq(10, 900, 3000)) {
      // Short strings before and after the long one.
      def shortStrings(size: Int) = List.fill(size / 10)("x" * 9)
      val record = shortStrings(before) ++ List("y" * long) ++ shortStrings(after)
      val direct = new CountingSink
      val stream = AvroOutputStream.binary[List[String]](strings, Encoder[List[String]]).to(direct).build()
      (1 to 50).foreach(_ => stream.write(record))
      stream.close()
      val generic = new CountingSink
      val binary = EncoderFactory.get().binaryEncoder(generic, null)
      val writer = new GenericDatumWriter[Any](strings)
      (1 to 50).foreach(_ => writer.write(Encoder[List[String]].encode(strings)(record), binary))
      binary.flush()
      withClue(s"$before bytes, a string of $long and $after bytes: ") {
        // The generic path fills the buffer with smaller writes, so it can use a little more of it.
        direct.calls should be <= (generic.calls * 4 / 3 + 1)
        direct.bytes.toByteArray shouldBe generic.bytes.toByteArray
      }
    }
  }

  test("larger records take one write each, and one more for a long byte array as on the generic path") {
    val strings = SchemaBuilder.array.items.stringType
    for (size <- Seq(2049, 3000, 8000)) withClue(s"records of about $size bytes: ") {
      val sink = new CountingSink
      val stream = AvroOutputStream.binary[List[String]](strings, Encoder[List[String]]).to(sink).build()
      (1 to 200).foreach(_ => stream.write(List.fill(size / 10 + 1)("x" * 9)))
      stream.close()
      sink.calls shouldBe 200
      write(size).calls should be <= 400
    }
  }
}
