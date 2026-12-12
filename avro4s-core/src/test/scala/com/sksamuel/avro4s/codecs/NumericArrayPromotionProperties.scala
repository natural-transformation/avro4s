package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.DecoderFactory
import org.scalacheck.Properties
import org.scalacheck.Prop.forAll

import java.io.{ByteArrayOutputStream, EOFException}
import scala.jdk.CollectionConverters.*
import scala.util.Using

object NumericArrayPromotionProperties extends Properties("Numeric array migration") {
  import DirectDecodeSupport.binaryOf

  private val ints = AvroSchema[List[Int]]
  private val longs = AvroSchema[List[Long]]
  private val floats = AvroSchema[List[Float]]
  private val doubles = AvroSchema[List[Double]]

  // Apache Avro's scalar promotions are independent of its array size check.
  // Compare bits so signed zeros remain distinct and NaN compares with NaN.
  private def promoted[A](values: List[A], writer: Schema, reader: Schema): List[Long] = {
    val bytes = binaryOf(writer.getElementType, values*)
    val input = DecoderFactory.get().binaryDecoder(bytes, null)
    val decode = new GenericDatumReader[Number](writer.getElementType, reader.getElementType)
    values.map(_ => java.lang.Double.doubleToLongBits(decode.read(null, input).doubleValue()))
  }

  private def migrate[A](schema: Schema, values: List[A])(using Decoder[List[A]]): List[List[A]] = {
    val binary = binaryOf(schema, values.asJava)
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[Any](new GenericDatumWriter[Any](schema))
    Using.resource(writer.create(schema, out))(_.append(values.asJava))
    List(
      Using.resource(AvroInputStream.binary[List[A]].from(binary).build(schema, schema))(_.iterator.next()),
      Using.resource(AvroInputStream.data[List[A]].from(out.toByteArray).build)(_.iterator.next())
    )
  }

  private def bits(d: Double): Long = java.lang.Double.doubleToLongBits(d)

  property("Avro 1.12.2 overestimates the required width of compact arrays in all five promotions") =
    forAll { (head: Byte, tail: List[Byte]) =>
      val values = (head :: tail).map(_.toInt % 64)
      def rejected[A: Decoder](writer: Schema, reader: Schema, data: List[?]): Boolean = {
        val bytes = binaryOf(writer, data.asJava)
        Using.resource(AvroInputStream.binary[A].from(bytes).build(writer, reader)) { in =>
          in.tryIterator.next().failed.toOption.exists { error =>
            Iterator.iterate(error)(_.getCause).takeWhile(_ != null).exists {
              case e: EOFException => Option(e.getMessage).exists(_.contains("Collection claims"))
              case _ => false
            }
          }
        }
      }
      rejected[List[Float]](ints, floats, values) &&
        rejected[List[Double]](ints, doubles, values) &&
        rejected[List[Float]](longs, floats, values.map(_.toLong)) &&
        rejected[List[Double]](longs, doubles, values.map(_.toLong)) &&
        rejected[List[Double]](floats, doubles, values.map(_.toFloat))
    }

  property("int and long arrays match scalar float and double promotions even across rounding boundaries") =
    forAll { (values: List[Long]) =>
      val large = values ++ List(Long.MinValue, (1L << 53) + 1, Long.MaxValue)
      val small = values.map(_.toInt) ++ List(Int.MinValue, (1 << 24) + 1, Int.MaxValue)
      val longFloat = promoted(large, longs, floats)
      val longDouble = promoted(large, longs, doubles)
      val intFloat = promoted(small, ints, floats)
      val intDouble = promoted(small, ints, doubles)
      migrate(longs, large).forall { decoded =>
        decoded == large && decoded.map(n => bits(n.toFloat)) == longFloat &&
          decoded.map(n => bits(n.toDouble)) == longDouble
      } && migrate(ints, small).forall { decoded =>
        decoded == small && decoded.map(n => bits(n.toFloat)) == intFloat &&
          decoded.map(n => bits(n.toDouble)) == intDouble
      }
    }

  property("float arrays including empty arrays and all IEEE bit patterns widen like single values") =
    forAll { (raw: List[Int]) =>
      val values = raw.map(java.lang.Float.intBitsToFloat)
      val expected = promoted(values, floats, doubles)
      migrate(floats, values).forall(_.map(n => bits(n.toDouble)) == expected)
    }

  property("compact values and custom transformations survive migration in both formats") =
    forAll { (raw: List[Byte], mask: Int) =>
      val values = raw.map(_.toInt % 64)
      val transformed = Decoder[List[Int]].map(_.map(_ ^ mask))
      val expected = values.map(n => (n ^ mask).toDouble)
      migrate(ints, values)(using transformed).forall(_.map(_.toDouble) == expected)
    }

  property("a truncated nonempty array never returns a partial value") =
    forAll { (head: Int, tail: List[Int], cut: Int) =>
      val bytes = binaryOf(ints, (head :: tail).asJava)
      val prefix = bytes.take(1 + Math.floorMod(cut, bytes.length - 1))
      Using.resource(AvroInputStream.binary[List[Int]].from(prefix).build(ints, ints)) { stream =>
        val results = stream.tryIterator
        results.next().failed.toOption.exists(_.isInstanceOf[EOFException]) && !results.hasNext
      }
    }
}
