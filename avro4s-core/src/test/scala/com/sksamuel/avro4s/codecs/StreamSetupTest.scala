package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.IndexedRecord
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, EOFException}
import java.nio.ByteBuffer
import java.util.concurrent.{Callable, CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import scala.util.{Failure, Success, Try}

object StreamSetupTest {
  case class Item(name: String, count: Int, tags: List[String])

  /** Counts preparations. Encodes an Int as a one-field record of `schema`. */
  final class CountingIntCodec extends Codec[Int] {
    val encoderPreparations = new AtomicInteger()
    val decoderPreparations = new AtomicInteger()

    def encode(schema: Schema): Int => AnyRef = {
      encoderPreparations.incrementAndGet()
      value => ImmutableRecord(schema, Vector(Int.box(value)))
    }

    def decode(schema: Schema): Any => Int = {
      decoderPreparations.incrementAndGet()
      value => value.asInstanceOf[IndexedRecord].get(0).asInstanceOf[Int]
    }
  }

  def intSchema(name: String = "CountedInt"): Schema =
    SchemaBuilder.record(name).fields().requiredInt("value").endRecord()

  def writeBinary(schema: Schema, encoder: Encoder[Int], values: Int*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Int](schema, encoder).to(out).build()
    values.foreach(stream.write)
    stream.close()
    out.toByteArray
  }

  def readBinary(schema: Schema, decoder: Decoder[Int], bytes: Array[Byte]): List[Int] = {
    val in = AvroInputStream.binary[Int](using decoder).from(bytes).build(schema, schema)
    val values = in.iterator.toList
    in.close()
    values
  }

  def writeData(schema: Schema, encoder: Encoder[Int], values: Int*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.data[Int](schema, encoder).to(out).build()
    values.foreach(stream.write)
    stream.close()
    out.toByteArray
  }
}

class StreamSetupTest extends AnyFunSuite with Matchers {
  import StreamSetupTest.*

  test("every stream prepares its codec once and encodes every value") {
    val codec = new CountingIntCodec
    val schema = intSchema()
    val first = writeBinary(schema, codec, 1, 2, 3)
    val second = writeBinary(schema, codec, 1, 2, 3)
    second shouldBe first
    readBinary(schema, codec, first) shouldBe List(1, 2, 3)
    readBinary(schema, codec, second) shouldBe List(1, 2, 3)
    // One preparation per stream, not per value. Streams never share a prepared function,
    // so a custom codec's function stays confined to the stream that prepared it.
    codec.encoderPreparations.get() shouldBe 2
    codec.decoderPreparations.get() shouldBe 2
  }

  test("one codec instance keeps its encoder and decoder functions apart") {
    val codec = new CountingIntCodec
    val schema = intSchema()
    // Alternate writes and reads with one instance that is both an encoder and a decoder.
    for (value <- 1 to 3) readBinary(schema, codec, writeBinary(schema, codec, value)) shouldBe List(value)
  }

  test("equal but distinct schema instances are prepared separately") {
    val codec = new CountingIntCodec
    val first = intSchema()
    val second = intSchema()
    first shouldBe second
    writeBinary(first, codec, 1) shouldBe writeBinary(second, codec, 1)
    codec.encoderPreparations.get() shouldBe 2
  }

  test("each schema gets the function prepared for it") {
    // The prepared function boxes the value as the field type of its own schema.
    // A function prepared for the int schema would fail on the long schema, and back.
    val preparations = new AtomicInteger()
    val codec = new Codec[Int] {
      def encode(schema: Schema): Int => AnyRef = {
        preparations.incrementAndGet()
        val isLong = schema.getField("value").schema().getType == Schema.Type.LONG
        value => ImmutableRecord(schema, Vector(if (isLong) Long.box(value.toLong) else Int.box(value)))
      }
      def decode(schema: Schema): Any => Int = value => value.asInstanceOf[IndexedRecord].get(0) match {
        case l: java.lang.Long => l.intValue
        case other => other.asInstanceOf[Int]
      }
    }
    val ints = intSchema("Ints")
    val longs = SchemaBuilder.record("Longs").fields().requiredLong("value").endRecord()
    for (value <- 1 to 3) {
      readBinary(ints, codec, writeBinary(ints, codec, value)) shouldBe List(value)
      readBinary(longs, codec, writeBinary(longs, codec, value)) shouldBe List(value)
    }
    // Six output streams, one preparation each.
    preparations.get() shouldBe 6
  }

  test("a failed preparation fails when the stream is built, and the next stream prepares again") {
    val attempts = new AtomicInteger()
    val encoder = new Encoder[Int] {
      def encode(schema: Schema): Int => AnyRef = {
        if (attempts.incrementAndGet() == 1) throw new IllegalStateException("preparation failed")
        value => ImmutableRecord(schema, Vector(Int.box(value)))
      }
    }
    val schema = intSchema()
    val builder = AvroOutputStream.binary[Int](schema, encoder).to(new ByteArrayOutputStream())
    intercept[IllegalStateException](builder.build()).getMessage shouldBe "preparation failed"
    readBinary(schema, new CountingIntCodec, writeBinary(schema, encoder, 7)) shouldBe List(7)
    writeBinary(schema, encoder, 8)
    // The failed build, then one preparation for each of the two later streams.
    attempts.get() shouldBe 3
  }

  test("streams built concurrently with the same instances encode and decode correctly") {
    val codec = new CountingIntCodec
    val schema = intSchema()
    val start = new CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(8)
    try {
      val results = (1 to 64).map { value =>
        executor.submit(new Callable[List[Int]] {
          override def call(): List[Int] = {
            require(start.await(10, TimeUnit.SECONDS), "Timed out waiting for test start")
            readBinary(schema, codec, writeBinary(schema, codec, value, -value))
          }
        })
      }
      start.countDown()
      results.map(_.get(20, TimeUnit.SECONDS)) shouldBe (1 to 64).map(v => List(v, -v))
    } finally {
      start.countDown()
      executor.shutdownNow()
    }
  }

  test("a binary stream over a byte array reads every record and then ends") {
    val codec = new CountingIntCodec
    val schema = intSchema()
    val bytes = writeBinary(schema, codec, 1, 2, 3)
    val in = AvroInputStream.binary[Int](using codec).from(bytes).build(schema, schema)
    val values = in.iterator
    values.next() shouldBe 1
    values.next() shouldBe 2
    values.next() shouldBe 3
    values.hasNext shouldBe false
    in.close()
    readBinary(schema, codec, Array.emptyByteArray) shouldBe Nil
  }

  test("byte arrays and input streams give the same values, and the same error for a string that is cut off") {
    val schema = SchemaBuilder.record("Text").fields().requiredString("value").endRecord()
    val encoder = new Encoder[String] {
      def encode(s: Schema): String => AnyRef = value => ImmutableRecord(s, Vector(new org.apache.avro.util.Utf8(value)))
    }
    val decoder = new Decoder[String] {
      def decode(s: Schema): Any => String = value => value.asInstanceOf[IndexedRecord].get(0).toString
    }
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[String](schema, encoder).to(out).build()
    stream.write("a longer text value")
    stream.close()
    val bytes = out.toByteArray
    val fromArray = AvroInputStream.binary[String](using decoder).from(bytes).build(schema, schema)
    val fromStream = AvroInputStream.binary[String](using decoder).from(new ByteArrayInputStream(bytes)).build(schema, schema)
    fromArray.iterator.toList shouldBe fromStream.iterator.toList

    val truncated = bytes.take(bytes.length - 3)
    val arrayError = Try(AvroInputStream.binary[String](using decoder).from(truncated).build(schema, schema).iterator.next())
    val streamError = Try(AvroInputStream.binary[String](using decoder)
      .from(new ByteArrayInputStream(truncated)).build(schema, schema).iterator.next())
    arrayError.failed.get.getClass shouldBe streamError.failed.get.getClass
    arrayError.failed.get shouldBe an[EOFException]
  }

  test("tryIterator over a byte array stops after the first failure, as over an input stream") {
    val schema = intSchema()
    val bytes = writeBinary(schema, new CountingIntCodec, 1, 2, 3)
    val failing = new Decoder[Int] {
      def decode(s: Schema): Any => Int = value => {
        val v = value.asInstanceOf[IndexedRecord].get(0).asInstanceOf[Int]
        if (v == 2) throw new IllegalArgumentException("two") else v
      }
    }
    def collect(in: AvroInputStream[Int]): List[String] = in.tryIterator.toList.map {
      case Success(v) => s"ok $v"
      case Failure(e) => s"failed ${e.getMessage}"
    }
    val fromArray = collect(AvroInputStream.binary[Int](using failing).from(bytes).build(schema, schema))
    val fromStream = collect(AvroInputStream.binary[Int](using failing).from(new ByteArrayInputStream(bytes)).build(schema, schema))
    fromArray shouldBe List("ok 1", "failed two")
    fromStream shouldBe fromArray
  }

  test("a ByteBuffer source reads its remaining bytes without advancing the buffer") {
    // A buffer view is a bounded source, just like a stream over that byte range.
    val codec = new CountingIntCodec
    val schema = intSchema()
    val bytes = writeBinary(schema, codec, 5, 6)
    val buffer = ByteBuffer.wrap(bytes)
    buffer.get()
    val in = AvroInputStream.binary[Int](using codec).from(buffer).build(schema, schema)
    in.iterator.toList shouldBe List(6)
    buffer.position() shouldBe 1
    val direct = ByteBuffer.allocateDirect(bytes.length).put(bytes).flip()
    AvroInputStream.binary[Int](using codec).from(direct).build(schema, schema).iterator.toList shouldBe List(5, 6)
    direct.position() shouldBe 0
  }

  test("a data stream without given schemas prepares the header decoder once per stream") {
    val writer = new CountingIntCodec
    val schema = intSchema()
    val bytes = writeData(schema, writer, 1, 2, 3, 4)
    val reader = new CountingIntCodec
    for (round <- 1 to 2) {
      val in = AvroInputStream.data[Int](using reader).from(bytes).build
      in.iterator.toList shouldBe List(1, 2, 3, 4)
      in.close()
      // The header schema is a new instance per stream, so each stream prepares once.
      reader.decoderPreparations.get() shouldBe round
    }
  }

  test("a data stream without given schemas retries a failed header preparation on the next record") {
    val schema = intSchema()
    val bytes = writeData(schema, new CountingIntCodec, 1, 2)
    val attempts = new AtomicInteger()
    val decoder = new Decoder[Int] {
      def decode(s: Schema): Any => Int = {
        if (attempts.incrementAndGet() == 1) throw new IllegalStateException("preparation failed")
        value => value.asInstanceOf[IndexedRecord].get(0).asInstanceOf[Int]
      }
    }
    // Building does not prepare: the failure surfaces at the first record.
    val in = AvroInputStream.data[Int](using decoder).from(bytes).build
    attempts.get() shouldBe 0
    val values = in.tryIterator.toList
    values.head.failed.get.getMessage shouldBe "preparation failed"
    values.tail shouldBe List(Success(2))
    attempts.get() shouldBe 2
  }

  test("a derived codec round trips through streams built per message") {
    val schema = AvroSchema[Item]
    val encoder = Encoder[Item]
    val decoder = Decoder[Item]
    for (i <- 1 to 3) {
      val item = Item(s"item-$i", i, List.fill(i)("t"))
      val out = new ByteArrayOutputStream()
      val stream = AvroOutputStream.binary[Item](schema, encoder).to(out).build()
      stream.write(item)
      stream.close()
      val in = AvroInputStream.binary[Item](using decoder).from(out.toByteArray).build(schema, schema)
      in.iterator.toList shouldBe List(item)
    }
  }
}
