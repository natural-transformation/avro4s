package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.util.UUID
import java.util.concurrent.{Callable, Executors}
import scala.jdk.CollectionConverters.*

object DirectDecodeStreamTest {
  case class Item(id: UUID, n: Int, tags: List[String])
  case class ItemWithDefault(id: UUID = new UUID(1L, 2L), n: Int, tags: List[String])
  sealed trait Colour
  case object Red extends Colour
  case object Green extends Colour
  case class Painted(colour: Colour, n: Int)
  case class Evolved(first: Int, second: Long, added: String = "dflt")
}

/**
  * Streams read directly when the writer schema equals the reader schema. These tests
  * compare them with the generic path, forced by a writer schema that differs only in a
  * property. They also pin failure behaviour: a conversion failure must leave the input
  * at the next record.
  */
class DirectDecodeStreamTest extends AnyFunSuite with Matchers {
  import DirectDecodeStreamTest.*
  import DirectDecodeSupport.outcome

  /** An equal schema plus one property: not equal, so streams take the generic path. */
  private def notEqual(schema: Schema): Schema = {
    val copy = new Schema.Parser().parse(schema.toString)
    copy.addProp("direct-decode-test", "generic")
    copy
  }

  /** Binary records written from generic records, so invalid values can be written too. */
  private def binary(schema: Schema, records: Seq[GenericData.Record]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val enc = EncoderFactory.get().binaryEncoder(out, null)
    val writer = new GenericDatumWriter[Any](schema)
    records.foreach(writer.write(_, enc))
    enc.flush()
    out.toByteArray
  }

  private def dataFile(schema: Schema, records: Seq[GenericData.Record]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[Any](new GenericDatumWriter[Any](schema)).create(schema, out)
    records.foreach(writer.append)
    writer.close()
    out.toByteArray
  }

  private def item(schema: Schema, id: String, n: Int): GenericData.Record = {
    val record = new GenericData.Record(schema)
    record.put("id", id)
    record.put("n", n)
    record.put("tags", java.util.List.of("a", "b"))
    record
  }

  /** Calls next() until the end, recording each outcome. Stops after 10 steps. */
  private def drain[T](iterator: Iterator[T]): List[Any] =
    Iterator.continually(iterator).takeWhile(_.hasNext).take(10).map(it => outcome(it.next())).toList

  private val goodId = "123e4567-e89b-12d3-a456-426614174000"

  test("binary iterator: a bad value fails its record only, like the generic path") {
    val schema = AvroSchema[Item]
    val bytes = binary(schema, Seq(item(schema, goodId, 1), item(schema, "not-a-uuid", 2), item(schema, goodId, 3)))
    def read(writer: Schema) = drain(AvroInputStream.binary[Item].from(bytes).build(writer, schema).iterator)
    val direct = read(schema)
    direct shouldBe read(notEqual(schema))
    direct.size shouldBe 3
    direct(1).asInstanceOf[Either[(Class[_], String), Item]].isLeft shouldBe true
    direct(2) shouldBe Right(Item(UUID.fromString(goodId), 3, List("a", "b")))
  }

  test("binary tryIterator stops after a failure, like the generic path") {
    val schema = AvroSchema[Item]
    val bytes = binary(schema, Seq(item(schema, goodId, 1), item(schema, "bad", 2), item(schema, goodId, 3)))
    def read(writer: Schema) = AvroInputStream.binary[Item].from(bytes).build(writer, schema).tryIterator.toList
      .map(_.toEither.left.map(e => (e.getClass, e.getMessage)))
    read(schema) shouldBe read(notEqual(schema))
  }

  test("a failing field with a default takes the default, like the generic path") {
    val schema = AvroSchema[ItemWithDefault]
    val bytes = binary(schema, Seq(item(schema, "bad", 1)))
    def read(writer: Schema) = drain(AvroInputStream.binary[ItemWithDefault].from(bytes).build(writer, schema).iterator)
    read(schema) shouldBe read(notEqual(schema))
    read(schema) shouldBe List(Right(ItemWithDefault(new UUID(1L, 2L), 1, List("a", "b"))))
  }

  test("an enum symbol without subtype fails its record only") {
    val base = AvroSchema[Painted]
    val enumSchema = SchemaBuilder.enumeration(base.getField("colour").schema().getName)
      .namespace(base.getField("colour").schema().getNamespace)
      .symbols((base.getField("colour").schema().getEnumSymbols.asScala :+ "Purple").toSeq*)
    val schema = SchemaBuilder.record(base.getName).namespace(base.getNamespace).fields()
      .name("colour").`type`(enumSchema).noDefault().requiredInt("n").endRecord()
    def painted(symbol: String, n: Int) = {
      val record = new GenericData.Record(schema)
      record.put("colour", new GenericData.EnumSymbol(enumSchema, symbol))
      record.put("n", n)
      record
    }
    val bytes = binary(schema, Seq(painted("Red", 1), painted("Purple", 2), painted("Green", 3)))
    def read(writer: Schema) = drain(AvroInputStream.binary[Painted].from(bytes).build(writer, schema).iterator)
    val direct = read(schema)
    direct shouldBe read(notEqual(schema))
    direct.head shouldBe Right(Painted(Red, 1))
    direct(2) shouldBe Right(Painted(Green, 3))
  }

  test("data files: iterator and tryIterator match the generic path, with given and embedded schemas") {
    val schema = AvroSchema[Item]
    val bytes = dataFile(schema, Seq(item(schema, goodId, 1), item(schema, "bad", 2), item(schema, goodId, 3)))
    def withReader(reader: Schema) = drain(AvroInputStream.data[Item].from(bytes).build(schema, reader).iterator)
    val direct = withReader(schema)
    direct shouldBe withReader(notEqual(schema))
    drain(AvroInputStream.data[Item].from(bytes).build.iterator) shouldBe direct
    def tried(reader: Schema) = AvroInputStream.data[Item].from(bytes).build(schema, reader).tryIterator.toList
      .map(_.toEither.left.map(e => (e.getClass, e.getMessage)))
    tried(schema) shouldBe tried(notEqual(schema))
  }

  test("differing writer schemas keep the generic path: reorder, removal, default and promotion") {
    val writer = SchemaBuilder.record("Evolved").namespace(AvroSchema[Evolved].getNamespace).fields()
      .requiredInt("second").requiredString("dropped").requiredInt("first").endRecord()
    val record = new GenericData.Record(writer)
    record.put("second", 7)
    record.put("dropped", "x")
    record.put("first", 3)
    val bytes = binary(writer, Seq(record, record))
    AvroInputStream.binary[Evolved].from(bytes).build(writer, AvroSchema[Evolved]).iterator.toList shouldBe
      List(Evolved(3, 7L, "dflt"), Evolved(3, 7L, "dflt"))
  }

  test("truncated input fails like the generic path") {
    val schema = AvroSchema[Item]
    val bytes = binary(schema, Seq(item(schema, goodId, 1))).dropRight(3)
    def read(writer: Schema) = outcome(AvroInputStream.binary[Item].from(bytes).build(writer, schema).iterator.next())
      .left.map(_._1)
    read(schema) shouldBe read(notEqual(schema))
  }

  test("a prepared direct reader is serializable and can be shared between threads") {
    val schema = AvroSchema[Item]
    val reader = Decoder[Item].directReader(schema)
    val buffer = new ByteArrayOutputStream()
    new ObjectOutputStream(buffer).writeObject(reader)
    val copy = new ObjectInputStream(new ByteArrayInputStream(buffer.toByteArray)).readObject().asInstanceOf[DirectReader[Item]]
    val bytes = binary(schema, Seq(item(schema, goodId, 5)))
    val expected = Item(UUID.fromString(goodId), 5, List("a", "b"))
    val pool = Executors.newFixedThreadPool(4)
    try {
      val tasks = (1 to 8).map(i => (if (i % 2 == 0) reader else copy): DirectReader[Item]).map { r =>
        new Callable[Seq[Item]] {
          def call(): Seq[Item] = (1 to 2000).map(_ => r.read(DecoderFactory.get().binaryDecoder(bytes, null)))
        }
      }
      pool.invokeAll(tasks.asJava).asScala.flatMap(_.get()).toSet shouldBe Set(expected)
    } finally pool.shutdown()
  }

  test("decoders returning Avro objects return fresh objects on every read") {
    val schema = SchemaBuilder.builder().stringType()
    // One datum: length 1 (zig-zag 2), then the byte 'a'. It is a valid string and a valid bytes value.
    val bytes = Array[Byte](2, 'a'.toByte)
    val reader = Decoder[org.apache.avro.util.Utf8].directReader(schema)
    val first = reader.read(DecoderFactory.get().binaryDecoder(bytes, null))
    val second = reader.read(DecoderFactory.get().binaryDecoder(bytes, null))
    first shouldBe second
    (first eq second) shouldBe false
    val bufferSchema = SchemaBuilder.builder().bytesType()
    val bufferReader = Decoder[java.nio.ByteBuffer].directReader(bufferSchema)
    val b1 = bufferReader.read(DecoderFactory.get().binaryDecoder(bytes, null))
    val b2 = bufferReader.read(DecoderFactory.get().binaryDecoder(bytes, null))
    b1 shouldBe b2
    (b1 eq b2) shouldBe false
  }
}
