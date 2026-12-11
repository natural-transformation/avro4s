package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.avroutils.DecimalBytes
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.math.{BigInteger, BigDecimal => JBigDecimal}
import java.nio.ByteBuffer

/**
  * The helpers behind the fast path of decimals against java.math.BigInteger. The codec tests
  * cannot tell when a decimal no longer takes that path, because both paths give equal results.
  */
class DecimalBytesTest extends AnyFunSuite with Matchers {

  /** Both sides of every power of two, where the number of bytes changes. */
  private val longs: Seq[Long] =
    (0 to 63).flatMap(bit => Seq(1L << bit, (1L << bit) - 1, -(1L << bit), -(1L << bit) - 1)) ++
      Seq(0L, 298049L, -298049L, 999999999999999999L, Long.MaxValue, Long.MinValue)

  test("the bytes and their number are those of BigInteger") {
    longs.foreach { value =>
      val expected = BigInteger.valueOf(value).toByteArray
      withClue(s"$value: ") {
        DecimalBytes.toByteArray(value) shouldBe expected
        DecimalBytes.byteLength(value) shouldBe expected.length
      }
    }
  }

  test("the bytes are written sign extended, at an offset, and nothing else is touched") {
    longs.foreach { value =>
      val minimal = BigInteger.valueOf(value).toByteArray
      val sign: Byte = if (value < 0) -1 else 0
      for (length <- minimal.length to 16) {
        val out = Array.fill[Byte](length + 5)(7)
        DecimalBytes.writeBigEndian(value, out, 2, length)
        out shouldBe Array[Byte](7, 7) ++ Array.fill(length - minimal.length)(sign) ++ minimal ++ Array[Byte](7, 7, 7)
      }
    }
  }

  test("bytes of every length that fits read back as BigInteger reads them") {
    longs.foreach { value =>
      for (length <- 1 to 8) {
        // The lowest `length` bytes of the value: any bytes are a valid number.
        val bytes = new Array[Byte](length)
        DecimalBytes.writeBigEndian(value, bytes, 0, length)
        val expected = new BigInteger(bytes).longValue
        val padded = Array[Byte](9, 9, 9) ++ bytes ++ Array[Byte](9)
        DecimalBytes.readLong(bytes, 0, length) shouldBe expected
        DecimalBytes.readLong(padded, 3, length) shouldBe expected
        val buffer = ByteBuffer.wrap(padded)
        DecimalBytes.readLong(buffer, 3, length) shouldBe expected
        buffer.position() shouldBe 0
      }
    }
  }

  test("1 to 8 bytes fit in a Long") {
    (-1 to 20).filter(DecimalBytes.fitsInLong) shouldBe (1 to 8)
  }

  test("the unscaled value of every decimal of at most 18 digits, whatever it was built from") {
    val unscaled = longs.filter(value => JBigDecimal.valueOf(value).precision <= DecimalBytes.MaxLongPrecision)
    unscaled.size should be > 200
    for (value <- unscaled; scale <- Seq(0, 1, 2, 10, 18)) {
      val decimals = Seq(
        JBigDecimal.valueOf(value, scale),
        new JBigDecimal(BigInteger.valueOf(value), scale),
        new JBigDecimal(JBigDecimal.valueOf(value, scale).toString))
      decimals.foreach { decimal =>
        DecimalBytes.unscaledLong(decimal) shouldBe value
        DecimalBytes.unscaledLongByScaling(decimal) shouldBe value
      }
    }
  }

  test("an unscaled value gives the decimal of Avro's conversion") {
    for (value <- longs; scale <- Seq(0, 2, 10)) {
      val expected = BigDecimal(new JBigDecimal(BigInteger.valueOf(value), scale))
      val actual = DecimalBytes.fromUnscaled(value, scale)
      actual shouldBe expected
      actual.scale shouldBe scale
      actual.mc shouldBe expected.mc
      actual.underlying shouldBe expected.underlying
    }
  }
}
