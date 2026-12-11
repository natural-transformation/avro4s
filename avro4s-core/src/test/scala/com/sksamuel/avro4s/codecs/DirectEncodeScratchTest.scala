package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.ScratchEncoder
import org.apache.avro.io.{EncoderFactory, Encoder => AvroEncoder}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
  * The scratch encoder of a stream implements Avro's binary encoding itself. Every
  * method must write the bytes Avro's own binary encoders write.
  */
class DirectEncodeScratchTest extends AnyFunSuite with Matchers {

  import DirectEncodeFixtures.strings

  /** Runs the same calls on a scratch encoder and on Avro's buffered and direct binary encoders. */
  private def same(calls: AvroEncoder => Unit): Unit = {
    def avro(direct: Boolean): Array[Byte] = {
      val out = new ByteArrayOutputStream()
      val encoder = if (direct) EncoderFactory.get().directBinaryEncoder(out, null) else EncoderFactory.get().binaryEncoder(out, null)
      calls(encoder)
      encoder.flush()
      out.toByteArray
    }
    val scratch = new ScratchEncoder(1)
    calls(scratch)
    val out = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(out, null)
    scratch.copyTo(binary)
    binary.flush()
    out.toByteArray shouldBe avro(direct = false)
    out.toByteArray shouldBe avro(direct = true)
  }

  test("numbers, booleans and nulls") {
    same { e =>
      e.writeNull()
      Seq(true, false).foreach(e.writeBoolean)
      Seq(0, 1, -1, 63, 64, -65, Int.MaxValue, Int.MinValue).foreach(e.writeInt)
      Seq(0L, 1L, -1L, Long.MaxValue, Long.MinValue, 1L << 35).foreach(e.writeLong)
      Seq(0f, -0f, Float.NaN, Float.MaxValue, Float.MinPositiveValue).foreach(e.writeFloat)
      Seq(0.0, -0.0, Double.NaN, Double.MaxValue, Double.NegativeInfinity).foreach(e.writeDouble)
    }
  }

  test("strings as String, Utf8 and CharSequence: empty, ASCII of any length, non-ASCII and lone surrogates") {
    val all = strings ++ Seq("a" * 63, "b" * 64, "c" * 100000, "ascii then é", "é then ascii", "x" * 62 + "\u0080")
    same { e =>
      all.foreach { s =>
        e.writeString(s)
        e.writeString(new Utf8(s))
        e.writeString(new java.lang.StringBuilder(s): CharSequence)
      }
    }
  }

  test("bytes, fixed and buffers") {
    val array = Array.tabulate[Byte](300)(_.toByte)
    same { e =>
      e.writeBytes(Array.emptyByteArray, 0, 0)
      e.writeBytes(array, 5, 200)
      e.writeBytes(array)
      e.writeBytes(ByteBuffer.allocate(0))
      e.writeBytes(ByteBuffer.wrap(array, 3, 40))
      e.writeBytes(ByteBuffer.wrap(array).asReadOnlyBuffer())
      val direct = ByteBuffer.allocateDirect(10)
      direct.put(array, 0, 10).flip()
      e.writeBytes(direct)
      e.writeFixed(array, 7, 9)
      e.writeFixed(array)
      e.writeFixed(ByteBuffer.wrap(array, 1, 4))
    }
  }

  test("enums, union indexes, arrays and maps") {
    same { e =>
      e.writeEnum(0)
      e.writeEnum(300)
      e.writeIndex(1)
      e.writeArrayStart()
      e.setItemCount(0)
      e.writeArrayEnd()
      e.writeArrayStart()
      e.setItemCount(2)
      e.startItem()
      e.writeInt(1)
      e.startItem()
      e.writeInt(2)
      e.writeArrayEnd()
      e.writeMapStart()
      e.setItemCount(1)
      e.startItem()
      e.writeString("k")
      e.writeLong(5)
      e.writeMapEnd()
    }
  }
}
