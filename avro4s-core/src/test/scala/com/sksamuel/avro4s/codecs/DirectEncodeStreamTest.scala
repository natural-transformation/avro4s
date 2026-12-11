package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.encoders.{MapDirectWriter, OptionDirectWriter, RecordDirectWriter, TypeUnionDirectWriter}
import com.sksamuel.avro4s.{Avro4sEncodingException, AvroOutputStream, DirectWriter, Encoder, GenericFallbackWriter}
import org.apache.avro.file.{DataFileReader, DataFileWriter, SeekableByteArrayInput}
import org.apache.avro.generic.{GenericDatumReader, GenericDatumWriter, GenericRecord}
import org.apache.avro.io.EncoderFactory
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.util.concurrent.{Callable, Executors, TimeUnit}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The streams use the direct path. Their output and failures must be those of the generic path. */
class DirectEncodeStreamTest extends AnyFunSuite with Matchers {

  import DirectEncodeFixtures.*

  private val outers = Seq(
    Outer(inner, None, Nil, None),
    Outer(inner, Some(Inner(2, "é")), List(inner, inner), Some("n")))

  /** A binary stream on the generic path: every value through encode and the generic writer, one encoder. */
  private def genericStream[T](encoder: Encoder[T], schema: Schema, values: Seq[T]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(out, null)
    val writer = new GenericDatumWriter[Any](schema)
    val encode = encoder.encode(schema)
    values.foreach(v => writer.write(encode(v), binary))
    binary.flush()
    out.toByteArray
  }

  private def binaryStream[T](encoder: Encoder[T], schema: Schema, values: Seq[T]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[T](schema, encoder).to(out).build()
    values.foreach(stream.write)
    stream.close()
    out.toByteArray
  }

  private def readData(bytes: Array[Byte]): List[GenericRecord] = {
    val reader = new DataFileReader[GenericRecord](new SeekableByteArrayInput(bytes), new GenericDatumReader[GenericRecord]())
    try reader.iterator.asScala.toList finally reader.close()
  }

  test("built-in encoders prepare direct writers, custom encoders the generic one") {
    outerEncoder.directWriter(outerSchema) shouldBe a[RecordDirectWriter[?]]
    Encoder.given_Encoder_Option[Inner](using innerEncoder).directWriter(outerSchema.getField("maybe").schema()) shouldBe a[OptionDirectWriter[?]]
    Encoder.mapEncoder[Int].directWriter(mapsSchema.getField("ints").schema()) shouldBe a[MapDirectWriter[?]]
    unionsEncoder.directWriter(unionsSchema) shouldBe a[RecordDirectWriter[?]]
    Encoder[String].directWriter(SchemaBuilder.builder.stringType) should not be a[GenericFallbackWriter[?]]
    Encoder[Long].directWriter(SchemaBuilder.builder.longType) should not be a[GenericFallbackWriter[?]]
    Encoder[Int].directWriter(SchemaBuilder.builder.stringType) shouldBe a[GenericFallbackWriter[?]]
  }

  test("a binary stream writes the bytes of the generic path, record after record") {
    binaryStream(outerEncoder, outerSchema, outers) shouldBe genericStream(outerEncoder, outerSchema, outers)
    val many = Seq.tabulate(200)(i => Outer(Inner(i, "x" * i), Option.when(i % 3 == 0)(inner), List.fill(i % 4)(inner), None))
    binaryStream(outerEncoder, outerSchema, many) shouldBe genericStream(outerEncoder, outerSchema, many)
  }

  test("a JSON stream keeps the generic path and its output") {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.json[Outer](outerSchema, outerEncoder).to(out).build()
    outers.foreach(stream.write)
    stream.close()
    val expected = new ByteArrayOutputStream()
    val json = EncoderFactory.get().jsonEncoder(outerSchema, expected)
    outers.foreach(o => new GenericDatumWriter[Any](outerSchema).write(outerEncoder.encode(outerSchema)(o), json))
    json.flush()
    out.toString("UTF-8") shouldBe expected.toString("UTF-8")
  }

  test("a data stream writes records that read back as the generic records") {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.data[Outer](outerSchema, outerEncoder).to(out).build()
    outers.foreach(stream.write)
    stream.close()
    val generic = outers.map { o =>
      val bytes = genericBytes(outerEncoder, outerSchema, o)
      new GenericDatumReader[GenericRecord](outerSchema).read(null, org.apache.avro.io.DecoderFactory.get().binaryDecoder(bytes, null))
    }
    readData(out.toByteArray) shouldBe generic.toList
  }

  test("an encoder error writes nothing, and the binary stream keeps working") {
    val ok1 = Fixed("abc", 1)
    val tooLong = Fixed("123456789", 2)
    val ok2 = Fixed("def", 3)
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Fixed](fixedSchema, fixedEncoder).to(out).build()
    stream.write(ok1)
    intercept[Avro4sEncodingException](stream.write(tooLong))
    stream.write(ok2)
    stream.close()
    out.toByteArray shouldBe genericStream(fixedEncoder, fixedSchema, Seq(ok1, ok2))
  }

  test("an encoder error is not wrapped, and the data stream keeps working") {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.data[Fixed](fixedSchema, fixedEncoder).to(out).build()
    stream.write(Fixed("abc", 1))
    intercept[Avro4sEncodingException](stream.write(Fixed("123456789", 2)))
    stream.write(Fixed("def", 3))
    stream.close()
    readData(out.toByteArray).map(_.get("other")) shouldBe List(1, 3)
  }

  test("a generic writer error leaves the binary stream as the generic path leaves it") {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Holder](holderSchema, holderEncoder).to(out).build()
    stream.write(Holder(1, None))
    val direct = intercept[Exception](stream.write(Holder(2, Some(5))))
    stream.flush()

    val expected = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(expected, null)
    val writer = new GenericDatumWriter[Any](holderSchema)
    val encode = holderEncoder.encode(holderSchema)
    writer.write(encode(Holder(1, None)), binary)
    val generic = intercept[Exception](writer.write(encode(Holder(2, Some(5))), binary))
    binary.flush()

    direct.getClass shouldBe generic.getClass
    // The bytes written before the failure (the first field) are kept, as on the generic path.
    out.toByteArray shouldBe expected.toByteArray
  }

  test("a generic writer error is wrapped by the data stream as DataFileWriter does") {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.data[Holder](holderSchema, holderEncoder).to(out).build()
    stream.write(Holder(1, None))
    intercept[DataFileWriter.AppendWriteException](stream.write(Holder(2, Some(5))))
    stream.write(Holder(3, None))
    stream.close()
    readData(out.toByteArray).map(_.get("first")) shouldBe List(1, 3)
  }

  test("prepared direct writers survive Java serialization, before and after use") {
    def roundTrip[A](value: A): A = {
      val bytes = new ByteArrayOutputStream()
      Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
      Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray)))(_.readObject().asInstanceOf[A])
    }
    val unions = Unions(Square(2, "sq"), Blue, Planet.Earth, Some(Circle(-0.5)), Some(Green), List(Circle(1)))
    val writer = unionsEncoder.directWriter(unionsSchema)
    roundTrip(writer).write(unions, new com.sksamuel.avro4s.ScratchEncoder(8))
    val maps = Maps(Map("a" -> 1), Map("b" -> None), Map("c" -> inner))
    val mapsWriter = mapsEncoder.directWriter(mapsSchema)
    mapsWriter.write(maps, new com.sksamuel.avro4s.ScratchEncoder(8))
    def bytesOf[T](w: DirectWriter[T], v: T) = {
      val scratch = new com.sksamuel.avro4s.ScratchEncoder(8)
      w.write(v, scratch)
      val out = new ByteArrayOutputStream()
      val binary = EncoderFactory.get().binaryEncoder(out, null)
      scratch.copyTo(binary)
      binary.flush()
      out.toByteArray
    }
    bytesOf(roundTrip(writer), unions) shouldBe genericBytes(unionsEncoder, unionsSchema, unions)
    bytesOf(roundTrip(mapsWriter), maps) shouldBe genericBytes(mapsEncoder, mapsSchema, maps)
    // A fallback writer rebuilds its transient generic writer after restoration.
    val fallback = new GenericFallbackWriter(innerEncoder, innerSchema)
    bytesOf(roundTrip(fallback), inner) shouldBe genericBytes(innerEncoder, innerSchema, inner)
  }

  test("one prepared writer is shared by many threads") {
    val writer = outerEncoder.directWriter(outerSchema)
    val pool = Executors.newFixedThreadPool(8)
    try {
      val tasks = (0 until 64).map { t =>
        pool.submit(new Callable[Boolean] {
          def call(): Boolean = (0 until 200).forall { i =>
            val value = Outer(Inner(t * 1000 + i, s"t$t-$i"), Option.when(i % 2 == 0)(inner), List.fill(i % 5)(inner), Some(s"$i"))
            val scratch = new com.sksamuel.avro4s.ScratchEncoder(16)
            writer.write(value, scratch)
            val out = new ByteArrayOutputStream()
            val binary = EncoderFactory.get().binaryEncoder(out, null)
            scratch.copyTo(binary)
            binary.flush()
            java.util.Arrays.equals(out.toByteArray, genericBytes(outerEncoder, outerSchema, value))
          }
        })
      }
      tasks.forall(_.get(60, TimeUnit.SECONDS)) shouldBe true
    } finally pool.shutdownNow()
  }
}
