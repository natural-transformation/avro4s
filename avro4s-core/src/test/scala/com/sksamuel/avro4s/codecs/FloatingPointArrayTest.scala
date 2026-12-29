package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.ArrayDecoder
import com.sksamuel.avro4s.encoders.BoxEncoder
import org.apache.avro.Schema
import org.apache.avro.io.{DecoderFactory, Encoder as AvroEncoder}
import org.scalatest.funsuite.AnyFunSuite

import java.io.{ByteArrayInputStream, EOFException}
import java.lang.management.ManagementFactory
import scala.reflect.ClassTag

object FloatingPointArrayTest {
  case class Frame(payload: Array[Byte], samples: Array[Float], weights: Array[Double], end: Int)
}

class FloatingPointArrayTest extends AnyFunSuite with StreamParity {
  import DirectDecodeSupport.*
  import DirectEncodeFixtures.{directBufferedBytes, directBytes, genericBytes}

  private val floats = AvroSchema[Array[Float]]
  private val doubles = AvroSchema[Array[Double]]
  private val floatValues = Array(0, 0x80000000, 1, 0x007fffff, 0x7f7fffff,
    0x7f800000, 0xff800000, 0x7fc12345, 0xffc54321, 0x7f812345).map(java.lang.Float.intBitsToFloat)
  private val doubleValues = Array(0L, 0x8000000000000000L, 1L, 0x000fffffffffffffL,
    0x7fefffffffffffffL, 0x7ff0000000000000L, 0xfff0000000000000L,
    0x7ff8123456789abcL, 0xfff8abcdef012345L, 0x7ff0123456789abcL).map(java.lang.Double.longBitsToDouble)
  private val sizes = List(0, 1, 7, 8, 15, 16, 17, 63, 64, 127, 128, 1023, 1024, 1025, 1536, 3072, 65537)

  private def checkBytes[T](encoder: Encoder[T], schema: Schema, value: T): Array[Byte] = {
    val expected = genericBytes(encoder, schema, value)
    directBytes(encoder, schema, value) shouldBe expected
    directBufferedBytes(encoder, schema, value) shouldBe expected
    expected
  }

  private def checkBits[T](decoder: Decoder[Array[T]], schema: Schema, bytes: Array[Byte],
                           expected: Array[T], bits: T => Long): Unit = {
    val expectedBits = expected.iterator.map(bits).toList
    generic(decoder, schema, bytes).iterator.map(bits).toList shouldBe expectedBits
    direct(decoder, schema, bytes).iterator.map(bits).toList shouldBe expectedBits
    // Avro knows the length of an exact ByteArrayInputStream. A subclass hides it, as a socket does.
    val in = new DecoderFactory().configureDecoderBufferSize(32)
      .binaryDecoder(new ByteArrayInputStream(bytes) {}, null)
    in.remainingBytes() shouldBe -1
    DirectStreamReading.read(decoder.directReader(schema), in).iterator.map(bits).toList shouldBe expectedBits
    in.isEnd shouldBe true
  }

  private def floatBits(value: Float): Long = java.lang.Float.floatToRawIntBits(value).toLong
  private def doubleBits(value: Double): Long = java.lang.Double.doubleToRawLongBits(value)

  test("float arrays preserve wire bytes, signed zeros and NaN payloads across lengths") {
    for (size <- sizes) {
      val values = Array.tabulate(size)(i => floatValues(i % floatValues.length))
      val bytes = checkBytes(Encoder[Array[Float]], floats, values)
      checkBits(Decoder[Array[Float]], floats, bytes, values, floatBits)
    }
  }

  test("double arrays preserve wire bytes, signed zeros and NaN payloads across lengths") {
    for (size <- sizes) {
      val values = Array.tabulate(size)(i => doubleValues(i % doubleValues.length))
      val bytes = checkBytes(Encoder[Array[Double]], doubles, values)
      checkBits(Decoder[Array[Double]], doubles, bytes, values, doubleBits)
    }
  }

  test("arrays between other fields keep their boundaries when the stream reuses its buffer after a failed write") {
    import FloatingPointArrayTest.Frame
    val schema = AvroSchema[Frame]
    val encoder = Encoder[Frame]
    val frame = Frame(Array.fill(600)(1.toByte), Array.tabulate(1025)(_.toFloat), Array.fill(32)(-0.25), 123)
    val last = frame.copy(samples = Array.fill(33)(1.5f), weights = Array.emptyDoubleArray, end = 456)
    val written = byStream(encoder, schema)(frame, frame.copy(weights = null), last)
    written shouldBe byGenericPath(encoder, schema)(frame, frame.copy(weights = null), last)
    written.outcomes shouldBe Seq("ok", classOf[NullPointerException].getName, "ok")
    val in = AvroInputStream.binary[Frame].from(written.bytes.toArray).build(schema, schema)
    try normalize(in.iterator.toList) shouldBe normalize(List(frame, last))
    finally in.close()
  }

  test("an oversized block fails before its byte length can wrap around") {
    intercept[Avro4sEncodingException](new ScratchEncoder(16).reserveArrayBlock(1 << 29, 8))
    val oversized = rawBytes { out => out.writeLong(1L << 61); out.writeLong(0) }
    intercept[UnsupportedOperationException](direct(Decoder[Array[Double]], doubles, oversized))
  }

  test("a huge count on a truncated stream of unknown length fails without allocating the claimed array") {
    val bytes = rawBytes { out => out.writeLong(10_000_000); out.writeFloat(1f) }
    val in = DecoderFactory.get().binaryDecoder(new ByteArrayInputStream(bytes) {}, null)
    in.remainingBytes() shouldBe -1
    val reader = Decoder[Array[Float]].directReader(floats)
    val threads = ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
    assume(threads.isThreadAllocatedMemorySupported && threads.isThreadAllocatedMemoryEnabled)
    val before = threads.getCurrentThreadAllocatedBytes
    intercept[EOFException](DirectStreamReading.read(reader, in))
    threads.getCurrentThreadAllocatedBytes - before should be < 10_000_000L
  }

  test("bulk blocks can grow or shrink after a first block spanning several chunks") {
    for (first <- List(20, 1025, 1536)) {
      val values = Array.tabulate(first + 60)(_.toFloat)
      val bytes = rawBytes { out =>
        for (block <- List(values.take(first), values.drop(first))) {
          out.writeLong(block.length)
          block.foreach(out.writeFloat(_))
        }
        out.writeLong(0)
      }
      checkBits(Decoder[Array[Float]], floats, bytes, values, floatBits)
    }
  }

  test("the array terminator cannot invalidate a view whose payload exactly fills the buffer") {
    def check[T](values: Array[T], width: Int, schema: Schema, encoder: Encoder[Array[T]]): Unit = {
      // The one-byte count and the payload fit. Only the final zero forces growth.
      val scratch = new ScratchEncoder(1 + values.length * width)
      encoder.directWriter(schema).write(values, scratch)
      scratch.toByteArray shouldBe genericBytes(encoder, schema, values)
    }
    check(Array.tabulate(31)(i => i + 0.5f), 4, floats, Encoder[Array[Float]])
    check(Array.tabulate(31)(i => i - 0.5d), 8, doubles, Encoder[Array[Double]])
  }

  test("small fields after a large array fit without copying its payload again") {
    val scratch = new ScratchEncoder(ScratchEncoder.InitialSize)
    val values = Array.tabulate(1024)(_.toFloat)
    Encoder[Array[Float]].directWriter(floats).write(values, scratch)
    val buffer = scratch.array
    scratch.writeLong(Long.MaxValue)
    scratch.writeBoolean(true)
    scratch.array should be theSameInstanceAs buffer
    scratch.toByteArray shouldBe (genericBytes(Encoder[Array[Float]], floats, values) ++
      rawBytes { out => out.writeLong(Long.MaxValue); out.writeBoolean(true) })
  }

  test("a validating decoder receives individual items, including in a block large enough for bulk reads") {
    val values = Array.tabulate(64)(_.toDouble)
    val bytes = genericBytes(Encoder[Array[Double]], doubles, values)
    val factory = DecoderFactory.get()
    val binary = factory.binaryDecoder(bytes, null)
    val validating = factory.validatingDecoder(doubles, binary)
    Decoder[Array[Double]].directReader(doubles).read(validating) shouldBe values
    binary.isEnd shouldBe true
  }

  private def blocks[T](values: Array[T], width: Int, write: (AvroEncoder, T) => Unit): Array[Byte] =
    rawBytes { out =>
      out.writeLong(1)
      write(out, values(0))
      out.writeLong(-(values.length - 2).toLong)
      out.writeLong((values.length - 2).toLong * width)
      values.slice(1, values.length - 1).foreach(value => write(out, value))
      out.writeLong(1)
      write(out, values.last)
      out.writeLong(0)
    }

  private def checkTruncation[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): Unit =
    for (length <- 0 until bytes.length) {
      val truncated = bytes.take(length)
      intercept[EOFException](direct(decoder, schema, truncated))
      val in = DecoderFactory.get().binaryDecoder(new ByteArrayInputStream(truncated), null)
      intercept[EOFException](DirectStreamReading.read(decoder.directReader(schema), in))
    }

  test("float arrays read mixed positive and byte-sized blocks and reject every truncated prefix") {
    val values = Array.tabulate(83)(i => floatValues(i % floatValues.length))
    val bytes = blocks(values, 4, (out, value) => out.writeFloat(value))
    checkBits(Decoder[Array[Float]], floats, bytes, values, floatBits)
    checkTruncation(Decoder[Array[Float]], floats, bytes)
  }

  test("double arrays read mixed positive and byte-sized blocks and reject every truncated prefix") {
    val values = Array.tabulate(83)(i => doubleValues(i % doubleValues.length))
    val bytes = blocks(values, 8, (out, value) => out.writeDouble(value))
    checkBits(Decoder[Array[Double]], doubles, bytes, values, doubleBits)
    checkTruncation(Decoder[Array[Double]], doubles, bytes)
  }

  private def arrayEncoder[T: ClassTag](element: Encoder[T]): Encoder[Array[T]] = {
    given Encoder[T] = element
    Encoder[Array[T]]
  }

  test("restoring array codecs through Java serialization preserves the specialized reader and writer") {
    import DirectDecodeParityTest.roundTrip
    def check[T](encoder: Encoder[Array[T]], decoder: Decoder[Array[T]], schema: Schema,
                 values: Array[T], bits: T => Long): Unit = {
      val restoredEncoder = roundTrip(encoder)
      val restoredDecoder = roundTrip(decoder)
      restoredEncoder.directWriter(schema).getClass shouldBe encoder.directWriter(schema).getClass
      restoredDecoder.directReader(schema).getClass shouldBe decoder.directReader(schema).getClass
      checkBits(restoredDecoder, schema, checkBytes(restoredEncoder, schema, values), values, bits)
    }
    check(Encoder[Array[Float]], Decoder[Array[Float]], floats, floatValues ++ floatValues, floatBits)
    check(Encoder[Array[Double]], Decoder[Array[Double]], doubles, doubleValues ++ doubleValues, doubleBits)
  }

  test("custom boxing functions still run with the standard float and double branch types") {
    val customFloat = new BoxEncoder[Float](v => Float.box(v.asInstanceOf[Float] + 1f), Schema.Type.FLOAT)
    val floatBytes = checkBytes(arrayEncoder(customFloat), floats, Array.fill(32)(1f))
    direct(Decoder[Array[Float]], floats, floatBytes) shouldBe Array.fill(32)(2f)

    val customDouble = new BoxEncoder[Double](v => Double.box(v.asInstanceOf[Double] + 1d), Schema.Type.DOUBLE)
    val doubleBytes = checkBytes(arrayEncoder(customDouble), doubles, Array.fill(32)(1d))
    direct(Decoder[Array[Double]], doubles, doubleBytes) shouldBe Array.fill(32)(2d)
  }

  test("custom float and double element codecs still transform every array element") {
    val floatEncoder = arrayEncoder(Encoder[Float].contramap[Float](_ + 10f))
    val floatDecoder = new ArrayDecoder(Decoder[Float].map(_ * 2f))
    val floatBytes = checkBytes(floatEncoder, floats, Array.tabulate(32)(_.toFloat))
    checkBits(floatDecoder, floats, floatBytes, Array.tabulate(32)(i => (i + 10) * 2f), floatBits)

    val doubleEncoder = arrayEncoder(Encoder[Double].contramap[Double](_ + 10d))
    val doubleDecoder = new ArrayDecoder(Decoder[Double].map(_ * 2d))
    val doubleBytes = checkBytes(doubleEncoder, doubles, Array.tabulate(32)(_.toDouble))
    checkBits(doubleDecoder, doubles, doubleBytes, Array.tabulate(32)(i => (i + 10) * 2d), doubleBits)
  }

  test("numeric element schemas retain generic conversion and rejection behavior") {
    for (tpe <- List(Schema.Type.INT, Schema.Type.LONG, Schema.Type.FLOAT, Schema.Type.DOUBLE)) {
      val schema = Schema.createArray(Schema.create(tpe))
      checkBytes(Encoder[Array[Float]], schema, Array(-1.5f, 0f, 123.25f))
      checkBytes(Encoder[Array[Double]], schema, Array(-1.5d, 0d, 123.25d))
      val bytes = genericBytes(Encoder[Array[Int]], schema, Array(-1, 0, 123))
      checkBits(Decoder[Array[Double]], schema, bytes, Array(-1d, 0d, 123d), doubleBits)
      if (tpe != Schema.Type.DOUBLE)
        checkBits(Decoder[Array[Float]], schema, bytes, Array(-1f, 0f, 123f), floatBits)
      else {
        val (expected, actual) = bothOutcomes(Decoder[Array[Float]], schema, bytes)
        actual shouldBe expected
        intercept[MatchError](direct(Decoder[Array[Float]], schema, bytes))
      }
    }
  }
}
