package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.{AvroTypeException, LogicalTypes, Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericDatumReader, GenericFixed, GenericRecord}
import org.apache.avro.io.DecoderFactory
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll

import java.math.RoundingMode.HALF_UP
import java.nio.ByteBuffer
import scala.util.Try

object DecimalDefaultProperties extends Properties("Decimal defaults") {
  private val writer = SchemaBuilder.record("Bill").fields().requiredInt("id").endRecord()
  private val amounts = for {
    precision <- Gen.oneOf(2, 8, 18, 19, 30)
    scale <- Gen.choose(0, precision)
    sign <- Gen.oneOf(-1, 1)
    digits <- Gen.listOfN(precision, Gen.choose(0, 9))
    unscaled <- Gen.frequency(
      4 -> Gen.const(BigInt(digits.mkString)),
      1 -> Gen.oneOf(BigInt(0), BigInt(1), BigInt(99), BigInt(10).pow(precision - 1)))
    tenths <- Gen.oneOf(0, 4, 5, 6, 9)
  } yield (precision, scale, BigDecimal((unscaled * 10 + tenths) * sign, scale + 1))

  // Resolve the generated field with Apache Avro, including JSON's mapping of bytes to characters.
  private def resolve(schema: Schema, raw: AnyRef): Array[Byte] = {
    val bill = Schema.createRecord("Bill", null, null, false)
    bill.setFields(java.util.List.of(
      new Schema.Field("id", Schema.create(Schema.Type.INT)),
      new Schema.Field("amount", schema, null, raw)))
    val parsed = new Schema.Parser().parse(bill.toString)
    val in = DecoderFactory.get().binaryDecoder(Array[Byte](2), null)
    val result = new GenericDatumReader[GenericRecord](writer, parsed).read(null, in)
    result.get("amount") match {
      case b: ByteBuffer =>
        val data = new Array[Byte](b.remaining())
        b.get(data)
        data
      case f: GenericFixed => f.bytes()
    }
  }

  private def decimal(precision: Int, scale: Int, fixed: Boolean): Schema = {
    val underlying = if (fixed) Schema.createFixed("Amount", null, null, 16) else Schema.create(Schema.Type.BYTES)
    LogicalTypes.decimal(precision, scale).addToSchema(underlying)
  }

  for (fixed <- List(false, true)) {
    val storage = if (fixed) "fixed" else "bytes"
    property(s"$storage resolves signed unscaled defaults and rounds half up") = forAll(amounts) {
      case (precision, scale, value) =>
        val target = decimal(precision, scale, fixed)
        val rounded = value.bigDecimal.setScale(scale, HALF_UP)
        if (rounded.precision > precision)
          Try(DefaultResolver(value, target)).failed.toOption.exists(_.isInstanceOf[AvroTypeException])
        else {
          val raw = DefaultResolver(value, target)
          val bytes = resolve(target, raw)
          val union = Schema.createUnion(Schema.create(Schema.Type.NULL), target)
          val optional = DefaultResolver(Some(value), union).asInstanceOf[Array[Byte]]
          val minimum = rounded.unscaledValue.toByteArray
          bytes.length == (if (fixed) 16 else minimum.length) &&
            new java.math.BigInteger(bytes) == rounded.unscaledValue && bytes.sameElements(optional)
        }
    }

    property(s"$storage rejects precision overflow including a carry from rounding") =
      forAll(Gen.choose(1, 30), Gen.oneOf(-1, 1), Gen.choose(0, 9)) { (precision, sign, last) =>
        val scale = precision / 2
        val limit = BigInt(10).pow(precision)
        val value = BigDecimal(((limit - 1) * 10 + last) * sign, scale + 1)
        val result = Try(DefaultResolver(value, decimal(precision, scale, fixed)))
        if (last < 5) result.isSuccess else result.failed.toOption.exists(_.isInstanceOf[AvroTypeException])
      }
  }

  property("string storage retains scale and text") = forAll(amounts) { case (_, _, value) =>
    DefaultResolver(value, BigDecimals.AsString.schema) == value.toString
  }

  property("raw byte buffers remain binary defaults under a decimal logical type") =
    forAll(Gen.choose(-99999999, 99999999)) { n =>
      val target = decimal(8, 2, fixed = false)
      val raw = BigInt(n).toByteArray
      resolve(target, DefaultResolver(ByteBuffer.wrap(raw), target)).sameElements(raw)
    }

  property("only a single fixed decimal without a bytes alternative moves before null") =
    forAll(Gen.choose(1, 16), Gen.alphaNumStr) { (size, suffix) =>
      val nullable = Schema.create(Schema.Type.NULL)
      val plain = Schema.createFixed("Plain" + suffix, null, "example", size)
      val amount = decimal(8, 2, fixed = true)
      val original = Schema.createUnion(nullable, plain)
      val ambiguous = Schema.createUnion(nullable, amount, plain)
      val optional = Schema.createUnion(nullable, amount)
      SchemaHelper.moveDefaultToHead(original, new Array[Byte](size)) == original &&
        SchemaHelper.moveDefaultToHead(ambiguous, new Array[Byte](16)) == ambiguous &&
        SchemaHelper.moveDefaultToHead(optional, new Array[Byte](16)) == Schema.createUnion(amount, nullable)
    }
}
