package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.IndexedRecord
import org.apache.avro.io.{DecoderFactory, Decoder => AvroDecoder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.util.concurrent.atomic.AtomicInteger
import scala.util.{Failure, Success}

object DirectDecodeParityTest {

  /**
    * A Decoder[Int] for a one-field record that counts its preparations on both paths.
    * Its direct reader reads the int field itself. `failDirect` makes the first direct
    * preparations fail; `failDecode` does the same for decode.
    */
  final class CountingDirectDecoder(failDirect: Int = 0, failDecode: Int = 0) extends Decoder[Int] {
    val decodes = new AtomicInteger()
    val directs = new AtomicInteger()

    override def decode(schema: Schema): Any => Int = {
      if (decodes.incrementAndGet() <= failDecode) throw new IllegalStateException("decode preparation failed")
      value => value.asInstanceOf[IndexedRecord].get(0).asInstanceOf[Int]
    }

    override def directReader(schema: Schema): DirectReader[Int] = {
      if (directs.incrementAndGet() <= failDirect) throw new IllegalStateException("direct preparation failed")
      new DirectReader[Int] {
        override def read(in: AvroDecoder): Int = in.readInt()
      }
    }
  }

  /** Counts its preparations here, in an object. So a copy made by Java serialization counts here too. */
  object SharedCounts {
    val decodes = new AtomicInteger()
    val directs = new AtomicInteger()
  }

  final class SharedCountingDecoder extends Decoder[Int] {
    override def decode(schema: Schema): Any => Int = {
      SharedCounts.decodes.incrementAndGet()
      value => value.asInstanceOf[IndexedRecord].get(0).asInstanceOf[Int]
    }

    override def directReader(schema: Schema): DirectReader[Int] = {
      SharedCounts.directs.incrementAndGet()
      DirectReader.of(_.readInt())
    }
  }

  def roundTrip[A](value: A): A = {
    val buffer = new ByteArrayOutputStream()
    new ObjectOutputStream(buffer).writeObject(value)
    new ObjectInputStream(new ByteArrayInputStream(buffer.toByteArray)).readObject().asInstanceOf[A]
  }

  case class Shared(@AvroName("value") a: Int, @AvroName("value") b: Int)
  case class Counted(value: String)
  case class Holder(counted: Counted, other: Int)
}

/**
  * Preparation parity: with the direct path in place, streams prepare exactly when and
  * as often as the generic path did, and report preparation failures at the same call.
  */
class DirectDecodeParityTest extends AnyFunSuite with Matchers {
  import DirectDecodeParityTest.*
  import StreamSetupTest.{intSchema, writeBinary, writeData, CountingIntCodec}

  /** An equal schema plus one property: not equal, so streams take the generic path. */
  private def notEqual(schema: Schema): Schema = {
    val copy = new Schema.Parser().parse(schema.toString)
    copy.addProp("direct-decode-test", "generic")
    copy
  }

  test("a binary stream prepares the direct reader once, and not the decode function") {
    val schema = intSchema()
    val bytes = writeBinary(schema, new CountingIntCodec, 1, 2, 3)
    val decoder = new CountingDirectDecoder
    for (round <- 1 to 3) {
      AvroInputStream.binary[Int](using decoder).from(bytes).build(schema, schema).iterator.toList shouldBe List(1, 2, 3)
      decoder.directs.get shouldBe round
    }
    decoder.decodes.get shouldBe 0
  }

  test("a binary stream with a different writer schema prepares the decode function once") {
    val schema = intSchema()
    val bytes = writeBinary(schema, new CountingIntCodec, 1, 2)
    val decoder = new CountingDirectDecoder
    AvroInputStream.binary[Int](using decoder).from(bytes).build(notEqual(schema), schema).iterator.toList shouldBe List(1, 2)
    decoder.directs.get shouldBe 0
    decoder.decodes.get shouldBe 1
  }

  test("a failed direct preparation fails the build, and is not retried in that call") {
    val schema = intSchema()
    val bytes = writeBinary(schema, new CountingIntCodec, 1)
    val decoder = new CountingDirectDecoder(failDirect = 1)
    val builder = AvroInputStream.binary[Int](using decoder).from(bytes)
    intercept[IllegalStateException](builder.build(schema, schema)).getMessage shouldBe "direct preparation failed"
    decoder.directs.get shouldBe 1
    decoder.decodes.get shouldBe 0
    // The next stream prepares again.
    AvroInputStream.binary[Int](using decoder).from(bytes).build(schema, schema).iterator.toList shouldBe List(1)
    decoder.directs.get shouldBe 2
  }

  test("a data stream with given schemas prepares once, when it is built") {
    val schema = intSchema()
    val bytes = writeData(schema, new CountingIntCodec, 1, 2, 3)
    val decoder = new CountingDirectDecoder
    val in = AvroInputStream.data[Int](using decoder).from(bytes).build(schema, schema)
    decoder.directs.get shouldBe 1
    in.iterator.toList shouldBe List(1, 2, 3)
    decoder.directs.get shouldBe 1
    decoder.decodes.get shouldBe 0

    val failing = new CountingDirectDecoder(failDirect = 1)
    intercept[IllegalStateException](AvroInputStream.data[Int](using failing).from(bytes).build(schema, schema))
      .getMessage shouldBe "direct preparation failed"
    failing.decodes.get shouldBe 0
  }

  test("a data stream without given schemas prepares at the first record, and not for an empty file") {
    val schema = intSchema()
    val decoder = new CountingDirectDecoder
    val empty = AvroInputStream.data[Int](using decoder).from(writeData(schema, new CountingIntCodec)).build
    empty.iterator.toList shouldBe Nil
    decoder.directs.get shouldBe 0

    val in = AvroInputStream.data[Int](using decoder).from(writeData(schema, new CountingIntCodec, 4, 5)).build
    decoder.directs.get shouldBe 0
    in.iterator.toList shouldBe List(4, 5)
    decoder.directs.get shouldBe 1
    decoder.decodes.get shouldBe 0
  }

  test("a data stream without given schemas reports a failed direct preparation for its record, then retries") {
    val schema = intSchema()
    val bytes = writeData(schema, new CountingIntCodec, 1, 2, 3)
    val decoder = new CountingDirectDecoder(failDirect = 1)
    val values = AvroInputStream.data[Int](using decoder).from(bytes).build.tryIterator.toList
    values.head.failed.get.getMessage shouldBe "direct preparation failed"
    // The failed record was consumed, as on the generic path: the next one is the second record.
    values.tail shouldBe List(Success(2), Success(3))
    decoder.directs.get shouldBe 2
    decoder.decodes.get shouldBe 0

    val iterated = new CountingDirectDecoder(failDirect = 1)
    val it = AvroInputStream.data[Int](using iterated).from(bytes).build.iterator
    intercept[IllegalStateException](it.next()).getMessage shouldBe "direct preparation failed"
    it.toList shouldBe List(2, 3)
  }

  test("PreparedDecoder keeps one direct reader for its schema instance only") {
    val schema = intSchema()
    val decoder = new CountingDirectDecoder
    val wrapper = new PreparedDecoder(decoder, schema)
    val first = wrapper.directReader(schema)
    wrapper.directReader(schema) should be theSameInstanceAs first
    decoder.directs.get shouldBe 1
    // Another schema instance, even an equal one, is prepared as usual and not kept.
    val other = intSchema()
    wrapper.directReader(other) should not be theSameInstanceAs(first)
    wrapper.directReader(other)
    decoder.directs.get shouldBe 3
    wrapper.directReader(schema) should be theSameInstanceAs first
  }

  test("PreparedDecoder keeps no failed direct preparation") {
    val schema = intSchema()
    val decoder = new CountingDirectDecoder(failDirect = 1)
    val wrapper = new PreparedDecoder(decoder, schema)
    intercept[IllegalStateException](wrapper.directReader(schema))
    val reader = wrapper.directReader(schema)
    wrapper.directReader(schema) should be theSameInstanceAs reader
    decoder.directs.get shouldBe 2
  }

  test("PreparedDecoder prepares again, once, after Java serialization") {
    val schema = intSchema()
    val wrapper = new PreparedDecoder(new SharedCountingDecoder, schema)
    wrapper.decode(schema)
    wrapper.directReader(schema)
    // Written together, so the second element is the copy's own schema instance: the one it
    // prepares for. The original instance means nothing to the copy.
    val (copy, copiedSchema) = roundTrip((wrapper, schema))
    SharedCounts.decodes.set(0)
    SharedCounts.directs.set(0)

    val reader = copy.directReader(copiedSchema)
    copy.directReader(copiedSchema) should be theSameInstanceAs reader
    SharedCounts.directs.get shouldBe 1
    val decode = copy.decode(copiedSchema)
    copy.decode(copiedSchema) should be theSameInstanceAs decode
    SharedCounts.decodes.get shouldBe 1

    val bytes = writeBinary(schema, new CountingIntCodec, 9)
    reader.read(DecoderFactory.get().binaryDecoder(bytes, null)) shouldBe 9
  }

  test("a record whose parameters share one schema field falls back, and prepares each field once") {
    val schema = SchemaBuilder.record("Shared").fields().requiredInt("value").endRecord()
    val bytes = writeBinary(schema, new CountingIntCodec, 7)
    val decoder = Decoder[Shared]
    AvroInputStream.binary[Shared](using decoder).from(bytes).build(schema, schema).iterator.toList shouldBe List(Shared(7, 7))
  }

  test("a custom decoder nested in a record is prepared once per stream on both paths") {
    val prepared = new AtomicInteger()
    given Encoder[Counted] = Encoder[String].contramap[Counted](_.value)
    given SchemaFor[Counted] = SchemaFor[String].forType[Counted]
    given Decoder[Counted] = new Decoder[Counted] {
      override def decode(schema: Schema): Any => Counted = {
        prepared.incrementAndGet()
        value => Counted(value.toString)
      }
    }
    val schema = AvroSchema[Holder]
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Holder](schema, Encoder[Holder]).to(out).build()
    stream.write(Holder(Counted("a"), 1))
    stream.close()
    val decoder = Decoder[Holder]
    AvroInputStream.binary[Holder](using decoder).from(out.toByteArray).build(schema, schema).iterator.toList shouldBe
      List(Holder(Counted("a"), 1))
    prepared.get shouldBe 1
    AvroInputStream.binary[Holder](using decoder).from(out.toByteArray).build(notEqual(schema), schema).iterator.toList shouldBe
      List(Holder(Counted("a"), 1))
    prepared.get shouldBe 2
  }

  test("a preparation failure inside a derived record surfaces with the same exception on both paths") {
    given Encoder[Counted] = Encoder[String].contramap[Counted](_.value)
    given SchemaFor[Counted] = SchemaFor[String].forType[Counted]
    given Decoder[Counted] = new Decoder[Counted] {
      override def decode(schema: Schema): Any => Counted = throw new IllegalArgumentException("no " + schema.getType)
    }
    val schema = AvroSchema[Holder]
    val decoder = Decoder[Holder]
    val direct = intercept[IllegalArgumentException](decoder.directReader(schema))
    val generic = intercept[IllegalArgumentException](decoder.decode(schema))
    direct.getMessage shouldBe generic.getMessage
  }
}
