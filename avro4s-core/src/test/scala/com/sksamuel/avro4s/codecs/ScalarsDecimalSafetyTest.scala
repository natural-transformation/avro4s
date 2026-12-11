package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.LogicalTypes.Decimal
import org.apache.avro.generic.{GenericData, GenericFixed}
import org.apache.avro.{Conversions, LogicalTypes, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.math.RoundingMode
import java.nio.ByteBuffer
import scala.util.{Random, Try}

/**
  * Pins the decimal codecs that skip BigInteger for small values. Each case is
  * compared with Avro's DecimalConversion, which the codecs used for every value before.
  */
class ScalarsDecimalSafetyTest extends AnyFunSuite with Matchers {

  private val random = new Random(8122026L)
  private val converter = new Conversions.DecimalConversion()

  private def bytesSchema(precision: Int, scale: Int): Schema =
    LogicalTypes.decimal(precision, scale).addToSchema(SchemaBuilder.builder.bytesType)

  private def fixedSchema(precision: Int, scale: Int, size: Int): Schema =
    LogicalTypes.decimal(precision, scale).addToSchema(SchemaBuilder.fixed(s"D${precision}_${scale}_$size").size(size))

  private def logical(schema: Schema) = schema.getLogicalType.asInstanceOf[Decimal]

  private def scaled(value: BigDecimal, schema: Schema) =
    value.underlying().setScale(logical(schema).getScale, RoundingMode.HALF_UP)

  private val bytesSchemas = Seq(bytesSchema(8, 2), bytesSchema(18, 4), bytesSchema(20, 0), bytesSchema(38, 10), bytesSchema(4, 0))
  private val fixedSchemas = Seq(fixedSchema(8, 2, 4), fixedSchema(8, 2, 8), fixedSchema(18, 0, 16), fixedSchema(6, 0, 3), fixedSchema(38, 6, 16))

  private def values: Seq[BigDecimal] =
    Seq("0", "-0", "0.005", "-0.005", "0.015", "298.49", "-298.49", "999999.99", "-999999.99", "1000000.00",
      "9999", "-9999", "10000", "127", "128", "-128", "-129", "255", "256", "32767", "32768", "-32769",
      "999999999999999999", "-999999999999999999", "9223372036854775807", "-9223372036854775808",
      "12345678901234567890.12", "1E+3", "1E-12", "-0.0000001").map(BigDecimal(_)) ++
      Seq.fill(400)(BigDecimal(BigInt(random.nextLong()) / BigInt(10).pow(random.nextInt(19)), random.nextInt(7)))

  private def sameOutcome[A](actual: => A, expected: => A)(check: (A, A) => Unit): Unit =
    (Try(actual), Try(expected)) match {
      case (scala.util.Success(a), scala.util.Success(e)) => check(a, e)
      case (scala.util.Failure(a), scala.util.Failure(e)) =>
        a.getClass shouldBe e.getClass
        a.getMessage shouldBe e.getMessage
      case (a, e) => fail(s"outcome differs: actual $a, expected $e")
    }

  test("bytes decimals encode to the same buffer, or fail the same way, as DecimalConversion") {
    bytesSchemas.foreach { schema =>
      val encode = Encoder[BigDecimal].encode(schema)
      values.foreach { value =>
        sameOutcome(encode(value).asInstanceOf[ByteBuffer], converter.toBytes(scaled(value, schema), schema, logical(schema))) { (a, e) =>
          a.position shouldBe e.position
          a.limit shouldBe e.limit
          a.capacity shouldBe e.capacity
          a.array().toSeq shouldBe e.array().toSeq
        }
      }
    }
  }

  test("fixed decimals encode to the same fixed, or fail the same way, as DecimalConversion") {
    fixedSchemas.foreach { schema =>
      val encode = Encoder[BigDecimal].encode(schema)
      values.foreach { value =>
        sameOutcome(encode(value).asInstanceOf[GenericFixed], converter.toFixed(scaled(value, schema), schema, logical(schema))) { (a, e) =>
          a.getClass shouldBe e.getClass
          a.getSchema shouldBe e.getSchema
          a.bytes().toSeq shouldBe e.bytes().toSeq
        }
      }
    }
  }

  private def checkDecoded(actual: BigDecimal, expected: BigDecimal): Unit = {
    actual shouldBe expected
    actual.scale shouldBe expected.scale
    actual.mc shouldBe expected.mc
    actual.underlying() shouldBe expected.underlying()
  }

  test("bytes decimals decode every buffer shape like DecimalConversion, without moving the buffer") {
    val lengths = (0 to 12) ++ Seq(17, 32)
    bytesSchemas.foreach { schema =>
      val decode = Decoder[BigDecimal].decode(schema)
      lengths.foreach { length =>
        val content = Array.fill[Byte](length)(random.nextInt(256).toByte)
        val padded = Array.fill[Byte](3)(9) ++ content ++ Array.fill[Byte](2)(7)
        val direct = ByteBuffer.allocateDirect(length).put(content).flip()
        val buffers = Seq(
          ByteBuffer.wrap(content),
          ByteBuffer.wrap(padded, 3, length),
          ByteBuffer.wrap(padded, 3, length).slice(),
          ByteBuffer.wrap(content).asReadOnlyBuffer(),
          direct)
        buffers.foreach { buffer =>
          val position = buffer.position
          sameOutcome(decode(buffer), BigDecimal(converter.fromBytes(buffer, schema, logical(schema))))(checkDecoded)
          buffer.position shouldBe position
        }
        sameOutcome(decode(content), BigDecimal(converter.fromBytes(ByteBuffer.wrap(content), schema, logical(schema))))(checkDecoded)
      }
    }
  }

  test("fixed decimals decode like DecimalConversion for every size") {
    (1 to 12).foreach { size =>
      // The largest precision Avro allows for this size.
      val maxDigits = math.floor(math.log10(math.pow(2, 8 * size - 1) - 1)).toInt
      val schema = fixedSchema(maxDigits, random.nextInt(math.min(maxDigits, 6)), size)
      val decode = Decoder[BigDecimal].decode(schema)
      (1 to 50).foreach { _ =>
        val fixed = new GenericData.Fixed(schema, Array.fill[Byte](size)(random.nextInt(256).toByte))
        sameOutcome(decode(fixed), BigDecimal(converter.fromFixed(fixed, schema, logical(schema))))(checkDecoded)
      }
    }
  }

  test("decimals round trip through every representation") {
    (bytesSchemas ++ fixedSchemas).foreach { schema =>
      val encode = Encoder[BigDecimal].encode(schema)
      val decode = Decoder[BigDecimal].decode(schema)
      values.foreach { value =>
        Try(encode(value)).foreach(encoded => decode(encoded) shouldBe BigDecimal(scaled(value, schema)))
      }
    }
  }

  test("decoders still reject unsupported inputs") {
    an[Avro4sDecodingException] should be thrownBy Decoder[BigDecimal].decode(bytesSchema(8, 2))("1.00")
    an[Avro4sDecodingException] should be thrownBy Decoder[BigDecimal].decode(fixedSchema(8, 2, 4))(Array[Byte](1))
  }
}
