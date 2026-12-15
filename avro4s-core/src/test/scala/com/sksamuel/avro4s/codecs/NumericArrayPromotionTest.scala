package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.apache.avro.io.EncoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayOutputStream, EOFException}
import scala.util.Using

/** Pins the Avro 1.12.2 limitation and the explicit writer-schema migration path. */
class NumericArrayPromotionTest extends AnyFunSuite with Matchers {
  private def array(tpe: Schema.Type): Schema = Schema.createArray(Schema.create(tpe))
  private val ints = array(Schema.Type.INT)
  private val intValues = java.util.List.of(Int.box(1), Int.box(2), Int.box(3))
  private val longs = array(Schema.Type.LONG)
  private val longValues = java.util.List.of(Long.box(1), Long.box(2), Long.box(3))
  private val floats = array(Schema.Type.FLOAT)
  private val floatValues = java.util.List.of(Float.box(1), Float.box(2), Float.box(3))
  private val doubles = array(Schema.Type.DOUBLE)
  private val raw = new Decoder[Any] {
    def decode(schema: Schema): Any => Any = identity
  }

  private def bytes(schema: Schema, value: AnyRef, container: Boolean): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new GenericDatumWriter[AnyRef](schema)
    if (container) {
      val file = new DataFileWriter[AnyRef](writer).create(schema, out)
      file.append(value)
      file.close()
    } else {
      val encoder = EncoderFactory.get().binaryEncoder(out, null)
      writer.write(value, encoder)
      encoder.flush()
    }
    out.toByteArray
  }

  private def writerValues[T: Decoder](schema: Schema, value: AnyRef): List[T] = {
    val binary = AvroInputStream.binary[T].from(bytes(schema, value, false)).build(schema, schema)
    val file = AvroInputStream.data[T].from(bytes(schema, value, true)).build
    List(Using.resource(binary)(_.iterator.next()), Using.resource(file)(_.iterator.next()))
  }

  test("Avro 1.12.2 rejects small promoted numeric arrays in binary and data sources") {
    // One array block of three integers, then the end-of-array marker.
    bytes(ints, intValues, false) shouldBe Array[Byte](6, 2, 4, 6, 0)
    val cases = List((ints, intValues, floats), (ints, intValues, doubles),
      (longs, longValues, floats), (longs, longValues, doubles), (floats, floatValues, doubles))
    val fast = GenericData.get.isFastReaderEnabled
    try for (enabled <- List(true, false)) {
      GenericData.get.setFastReaderEnabled(enabled)
      for ((writer, value, reader) <- cases; container <- List(false, true)) {
        val payload = bytes(writer, value, container)
        val stream = if (container) AvroInputStream.data[Any](using raw).from(payload).buildWithReaderSchema(reader)
          else AvroInputStream.binary[Any](using raw).from(payload).build(writer, reader)
        val error = Using.resource(stream)(s => intercept[Exception](s.iterator.next()))
        val causes = Iterator.iterate(error: Throwable)(_.getCause).takeWhile(_ != null).toList
        causes.exists(e => e.isInstanceOf[EOFException] && e.getMessage.contains("Collection claims 3 elements")) shouldBe true
      }
    } finally GenericData.get.setFastReaderEnabled(fast)
  }

  test("read with the writer schema, then widen explicitly for binary and data sources") {
    writerValues[List[Int]](ints, intValues).foreach { values =>
      values.map(_.toFloat) shouldBe List(1.0f, 2.0f, 3.0f)
      values.map(_.toDouble) shouldBe List(1.0, 2.0, 3.0)
    }
    writerValues[List[Long]](longs, longValues).foreach { values =>
      values.map(_.toFloat) shouldBe List(1.0f, 2.0f, 3.0f)
      values.map(_.toDouble) shouldBe List(1.0, 2.0, 3.0)
    }
    writerValues[List[Float]](floats, floatValues).foreach(_.map(_.toDouble) shouldBe List(1.0, 2.0, 3.0))
  }

  test("a wider Scala target accepts all five floating-point promotions using the actual writer schema") {
    for ((schema, values) <- List(ints -> intValues, longs -> longValues)) {
      writerValues[List[Float]](schema, values).foreach(_ shouldBe List(1.0f, 2.0f, 3.0f))
      writerValues[List[Double]](schema, values).foreach(_ shouldBe List(1.0, 2.0, 3.0))
    }
    writerValues[List[Double]](floats, floatValues).foreach(_ shouldBe List(1.0, 2.0, 3.0))
  }

  test("explicit widening runs after the caller's existing decoder transformations") {
    val transformed = Decoder[List[Int]].map(_.map(_ + 10))
    writerValues[List[Int]](ints, intValues)(using transformed).foreach(
      _.map(_.toDouble) shouldBe List(11.0, 12.0, 13.0))
  }

  test("the writer-schema recipe still rejects incomplete array input") {
    val stream = AvroInputStream.binary[List[Int]].from(Array[Byte](6, 2)).build(ints, ints)
    Using.resource(stream)(s => intercept[EOFException](s.iterator.next()))
  }
}
