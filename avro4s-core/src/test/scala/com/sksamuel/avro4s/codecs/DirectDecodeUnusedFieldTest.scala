package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroTypeException, Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.io.{DecoderFactory, Encoder as AvroEncoder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.nio.ByteBuffer

object DirectDecodeUnusedFieldTest {
  case class Small(a: Int, z: Int)
}

/**
  * A schema can have fields that the case class does not have, for example a data file that
  * is read into a smaller class. Their values are dropped, but Avro's checks still apply to
  * them: a corrupt record must fail, as it does on the generic path.
  */
class DirectDecodeUnusedFieldTest extends AnyFunSuite with Matchers {
  import DirectDecodeUnusedFieldTest.*
  import DirectDecodeSupport.*

  private lazy val decoder = Decoder[Small]

  // Small has the fields a and z. The others are unused.
  private val schema: Schema = SchemaBuilder.record("Small").fields()
    .requiredInt("a")
    .name("e").`type`(SchemaBuilder.enumeration("E").symbols("A", "B")).noDefault()
    .requiredString("s")
    .name("u").`type`().unionOf().nullType().and().intType().endUnion().noDefault()
    .requiredBytes("b")
    .requiredInt("z")
    .endRecord()

  private def writeSmall(e: AvroEncoder)(enumIndex: Int = 0, unionIndex: Int = 0): Unit = {
    e.writeInt(1)
    e.writeEnum(enumIndex)
    e.writeString("text")
    e.writeIndex(unionIndex)
    e.writeBytes(Array[Byte](1, 2))
    e.writeInt(5)
  }

  /** Both paths read the same from these bytes. Returns the first outcome. */
  private def firstOutcome(bytes: Array[Byte]): Any = {
    val (generic, direct) = bothStreams(decoder, schema, bytes)
    direct shouldBe generic
    direct.head
  }

  test("a valid record is read whatever the types of its unused fields are") {
    val every = SchemaBuilder.record("Small").fields()
      .requiredInt("a").requiredBoolean("bool").requiredLong("long").requiredFloat("float").requiredDouble("double")
      .requiredString("string").requiredBytes("bytes")
      .name("fixed").`type`(SchemaBuilder.fixed("F").size(3)).noDefault()
      .name("enum").`type`(SchemaBuilder.enumeration("E").symbols("A", "B")).noDefault()
      .name("nothing").`type`().nullType().noDefault()
      .name("ints").`type`().array().items().intType().noDefault()
      .name("longs").`type`().map().values().longType().noDefault()
      .name("inner").`type`().record("Inner").fields().requiredInt("x").optionalString("y").endRecord().noDefault()
      .optionalLong("option")
      .requiredInt("z")
      .endRecord()
    val bytes = rawBytes { e =>
      e.writeInt(1); e.writeBoolean(true); e.writeLong(2L); e.writeFloat(3f); e.writeDouble(4d)
      e.writeString("5"); e.writeBytes(Array[Byte](6)); e.writeFixed(Array[Byte](7, 8, 9)); e.writeEnum(1); e.writeNull()
      e.writeArrayStart(); e.setItemCount(2); e.startItem(); e.writeInt(10); e.startItem(); e.writeInt(11); e.writeArrayEnd()
      e.writeMapStart(); e.setItemCount(1); e.startItem(); e.writeString("k"); e.writeLong(12L); e.writeMapEnd()
      e.writeInt(13); e.writeIndex(1); e.writeString("14")
      e.writeIndex(1); e.writeLong(15L)
      e.writeInt(16)
    }
    val (generic, direct) = bothOutcomes(decoder, every, bytes)
    direct shouldBe generic
    direct shouldBe (Right(normalize(Small(1, 16))), 0)

    // The reader also works after Java serialization.
    val buffer = new ByteArrayOutputStream()
    new ObjectOutputStream(buffer).writeObject(decoder.directReader(every))
    val copy = new ObjectInputStream(new ByteArrayInputStream(buffer.toByteArray)).readObject().asInstanceOf[DirectReader[Small]]
    copy.read(DecoderFactory.get().binaryDecoder(bytes, null)) shouldBe Small(1, 16)
  }

  test("an enum index out of range in an unused field") {
    firstOutcome(rawBytes(writeSmall(_)(enumIndex = 7))) shouldBe
      Left((classOf[AvroTypeException], "Enumeration out of range: must be in [0, 2), but received 7"))
  }

  test("a union index out of range in an unused field") {
    firstOutcome(rawBytes(writeSmall(_)(unionIndex = 5))) shouldBe
      Left((classOf[AvroTypeException], "Union branch index out of range: must be in [0, 2), but received 5"))
  }

  test("a negative string length in an unused field") {
    firstOutcome(rawBytes { e => e.writeInt(1); e.writeEnum(0); e.writeLong(-3L); e.writeIndex(0); e.writeBytes(Array[Byte]()); e.writeInt(5) })
      .asInstanceOf[Either[Any, Any]].isLeft shouldBe true
  }

  test("a negative bytes length in an unused field") {
    firstOutcome(rawBytes { e => e.writeInt(1); e.writeEnum(0); e.writeString("s"); e.writeIndex(0); e.writeLong(-9L); e.writeInt(5) })
      .asInstanceOf[Either[Any, Any]].isLeft shouldBe true
  }

  test("a data stream skips the block that starts with a corrupt unused field") {
    val small = SchemaBuilder.record("Small").fields().requiredInt("a")
      .name("u").`type`().unionOf().nullType().and().intType().endUnion().noDefault().requiredInt("z").endRecord()
    def record(a: Int, unionIndex: Int) = ByteBuffer.wrap(rawBytes { e => e.writeInt(a); e.writeIndex(unionIndex); e.writeInt(10 * a) })
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[Any](new GenericDatumWriter[Any](small)).create(small, out)
    for (block <- Seq(Seq(record(1, 0), record(2, 0)), Seq(record(99, 5), record(3, 0)), Seq(record(4, 0)))) {
      block.foreach(writer.appendEncoded)
      writer.sync()
    }
    writer.close()
    val read = AvroInputStream.data[Small](using decoder).from(out.toByteArray).build.tryIterator.take(20).toList
    read.map(_.toOption) shouldBe List(Some(Small(1, 10)), Some(Small(2, 20)), None, None, Some(Small(4, 40)))
    read(2).failed.get shouldBe a[AvroTypeException]
    read(3).failed.get.asInstanceOf[SkippedDataFileRecordsException].skippedRecords shouldBe 1L
  }
}
