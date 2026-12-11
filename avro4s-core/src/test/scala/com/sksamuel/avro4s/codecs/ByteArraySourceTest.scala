package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, EOFException, InputStream}
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.{GZIPInputStream, GZIPOutputStream}

object ByteArraySourceTest {
  final case class Reading(time: Long, value: Int)

  /** A type without a given or derivable decoder. */
  final class Handle(val id: Int)

  val handleDecoder: Decoder[Handle] = new Decoder[Handle] {
    def decode(schema: Schema): Any => Handle = value => new Handle(value.asInstanceOf[Int])
  }

  /** Unlike the built-in String decoder, so a test sees which of the two decoded. */
  val upperCase: Decoder[String] = new Decoder[String] {
    def decode(schema: Schema): Any => String = value => value.toString.toUpperCase
  }

  /** Unzips every source. It overrides the one method that all the others call. */
  final class UnzippingBuilder(format: AvroFormat) extends AvroInputStreamBuilder[Int](format) {
    override def from(in: InputStream): AvroInputStreamBuilderWithSource[Int] = super.from(new GZIPInputStream(in))
  }

  /** Reads one byte of every source itself, and passes the rest of the same source on. */
  final class SkippingBuilder extends AvroInputStreamBuilder[Int](AvroFormat.Binary) {
    override def from(in: InputStream): AvroInputStreamBuilderWithSource[Int] = { in.read(); super.from(in) }
  }
}

/** Input streams over byte arrays and ByteBuffers, and the two public builder classes. */
class ByteArraySourceTest extends AnyFunSuite with Matchers {
  import ByteArraySourceTest.*

  private val ints = Schema.create(Schema.Type.INT)
  private val strings = Schema.create(Schema.Type.STRING)
  // Avro writes a small int as one zigzag byte: 2 is 1, 4 is 2, 6 is 3.
  private val oneTwoThree = Array[Byte](2, 4, 6)

  private def gzip(bytes: Array[Byte]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val zip = new GZIPOutputStream(out)
    zip.write(bytes)
    zip.close()
    out.toByteArray
  }

  private def read(source: AvroInputStreamBuilderWithSource[Int]): List[Int] = source.build(ints, ints).iterator.toList

  test("the builder constructor uses the decoder that is passed to it") {
    val text = new ByteArrayInputStream(Array[Byte](4, 'h', 'i'))
    new AvroInputStreamBuilderWithSource[String](AvroFormat.Binary, text)(using upperCase)
      .build(strings, strings).iterator.toList shouldBe List("HI")
    val json = new ByteArrayInputStream("\"hi\"".getBytes("UTF-8"))
    new AvroInputStreamBuilderWithSource[String](AvroFormat.Json, json)(using upperCase)
      .build(strings, strings).iterator.toList shouldBe List("HI")
  }

  test("the builder constructor needs no other decoder than the one that is passed to it") {
    scala.compiletime.testing.typeCheckErrors(
      """new AvroInputStreamBuilderWithSource[Handle](AvroFormat.Binary, new ByteArrayInputStream(Array[Byte](2)))(using handleDecoder)"""
    ) shouldBe Nil
  }

  test("compiled code finds the builder constructor it was linked to") {
    val constructors = classOf[AvroInputStreamBuilderWithSource[?]].getConstructors.toList
    constructors.map(_.getParameterTypes.toList) shouldBe List(List(classOf[AvroFormat], classOf[InputStream], classOf[Decoder[?]]))
  }

  test("two streams built from one builder share its source: the first one reads it all") {
    for (source <- List(AvroInputStream.binary[Int].from(oneTwoThree), AvroInputStream.binary[Int].from(ByteBuffer.wrap(oneTwoThree)))) {
      val first = source.build(ints, ints)
      val second = source.build(ints, ints)
      first.iterator.toList shouldBe List(1, 2, 3)
      second.iterator.toList shouldBe Nil
    }
  }

  test("a build that fails leaves the bytes for the next build") {
    val attempts = new AtomicInteger()
    val failingOnce = new Decoder[Int] {
      def decode(schema: Schema): Any => Int = {
        if (attempts.incrementAndGet() == 1) throw new IllegalStateException("preparation failed")
        value => value.asInstanceOf[Int]
      }
    }
    val source = AvroInputStream.binary[Int](using failingOnce).from(oneTwoThree)
    intercept[IllegalStateException](read(source)).getMessage shouldBe "preparation failed"
    read(source) shouldBe List(1, 2, 3)
  }

  test("a builder that overrides from(InputStream) sees byte arrays and ByteBuffers too") {
    val zipped = gzip(oneTwoThree)
    val binary = new UnzippingBuilder(AvroFormat.Binary)
    read(binary.from(new ByteArrayInputStream(zipped))) shouldBe List(1, 2, 3)
    read(binary.from(zipped)) shouldBe List(1, 2, 3)
    read(binary.from(ByteBuffer.wrap(zipped))) shouldBe List(1, 2, 3)
    read(new UnzippingBuilder(AvroFormat.Json).from(gzip("1 2".getBytes("UTF-8")))) shouldBe List(1, 2)
  }

  test("bytes that an overridden from(InputStream) has read are not read again") {
    read(new SkippingBuilder().from(new ByteArrayInputStream(oneTwoThree))) shouldBe List(2, 3)
    read(new SkippingBuilder().from(oneTwoThree)) shouldBe List(2, 3)
    read(new SkippingBuilder().from(ByteBuffer.wrap(oneTwoThree))) shouldBe List(2, 3)
  }

  test("a byte array that ends inside a number fails with EOFException and ends the iterator") {
    // Pins a difference to input streams. Avro's stream decoder reads the missing byte from
    // what is left in its buffer. It fails with InvalidNumberEncodingException: Invalid int
    // encoding, and its iterator then goes on. In place, the array ends where it ends.
    val whole = Array(0x80, 0x80, 0x80, 0x80, 0x80, 0x40, 0xd8, 0x04).map(_.toByte)
    val cut = whole.dropRight(1)
    val schema = AvroSchema[Reading]
    val builder = AvroInputStream.binary[Reading]
    builder.from(whole).build(schema, schema).iterator.toList shouldBe List(Reading(1L << 40, 300))
    for (source <- List(builder.from(cut), builder.from(ByteBuffer.wrap(cut)))) {
      val readings = source.build(schema, schema).iterator
      readings.hasNext shouldBe true
      intercept[EOFException](readings.next())
      readings.hasNext shouldBe false
    }
  }
}
