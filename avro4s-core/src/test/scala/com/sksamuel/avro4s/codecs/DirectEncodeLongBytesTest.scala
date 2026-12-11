package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroOutputStream, AvroSchema, DirectStreamWriter, Encoder, SchemaFor, ScratchEncoder}
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.apache.avro.io.EncoderFactory
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite

import java.io.OutputStream
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer

object DirectEncodeLongBytesTest {

  final case class File(id: Int, name: String, content: Array[Byte], thumbnail: ByteBuffer, end: Long)
  val fileSchema: Schema = AvroSchema[File]
  val fileEncoder: Encoder[File] = Encoder[File]

  /** A value whose encoder is the user's own, so Avro's generic writer writes it. */
  final case class Custom(value: AnyRef)
  final case class Note(id: Int, body: Custom, more: List[Custom], end: Long)
  given Encoder[Custom] = new Encoder[Custom] {
    def encode(schema: Schema): Custom => AnyRef = _.value
  }
  val noteEncoder: Encoder[Note] = Encoder[Note]

  def noteSchema(custom: Schema): Schema = SchemaBuilder.record("Note").fields()
    .requiredInt("id").name("body").`type`(custom).noDefault()
    .name("more").`type`(Schema.createArray(custom)).noDefault()
    .requiredLong("end").endRecord()

  /** A list that hands out one and the same buffer, with another content for every item. */
  final class ReusedBuffer(length: Int) extends java.util.AbstractList[ByteBuffer] {
    private val bytes = new Array[Byte](length)
    def size: Int = 3
    def get(index: Int): ByteBuffer = {
      java.util.Arrays.fill(bytes, index.toByte)
      ByteBuffer.wrap(bytes)
    }
  }
}

/**
  * The scratch encoder of a stream keeps the first long value of a record outside its array,
  * and copies it only when the record is complete. See also DirectEncodeLongStringTest.
  */
class DirectEncodeLongBytesTest extends AnyFunSuite with StreamParity {
  import DirectEncodeLongBytesTest.*

  // Around the sizes where long values and records are treated differently: 512 and 2048 bytes.
  private val lengths = Seq(0, 1, 100, 511, 512, 513, 2030, 2047, 2048, 2049, 5000)
  private val bytes = SchemaBuilder.builder.bytesType

  private def content(length: Int): Array[Byte] = Array.tabulate[Byte](length)(_.toByte)

  /** A buffer over the middle of a larger array. */
  private def slice(length: Int): ByteBuffer = ByteBuffer.wrap(content(length + 20), 10, length)

  /** A buffer over the start of a larger array. */
  private def start(length: Int): ByteBuffer = ByteBuffer.wrap(content(length + 20), 0, length)

  test("byte arrays and buffers, with other values around them") {
    val files = for (a <- lengths; b <- lengths; buffer <- Seq(start(b), slice(b))) yield File(1, "name", content(a), buffer, 5L)
    streamsLikeGenericPath(fileEncoder, fileSchema)(files*)
    val writer = DirectStreamWriter.prepare(fileEncoder, fileSchema)
    files.foreach(file => writer.toBytes(file).toSeq shouldBe byGenericPath(fileEncoder, fileSchema)(file).bytes)
  }

  test("byte arrays and strings on their own, in lists and in unions") {
    streamsLikeGenericPath(Encoder[Array[Byte]], bytes)(lengths.map(content)*)
    streamsLikeGenericPath(Encoder[ByteBuffer], bytes)(lengths.flatMap(n => Seq(start(n), slice(n), slice(n).asReadOnlyBuffer))*)
    streamsLikeGenericPath(Encoder[String], bytes)(lengths.map("x" * _)*)
    streamsLikeGenericPath(Encoder[List[Array[Byte]]], Schema.createArray(bytes))(lengths.map(content).toList, lengths.reverse.map(content).toList)
    streamsLikeGenericPath(Encoder[Option[Array[Byte]]], SchemaBuilder.unionOf.nullType.and.bytesType.endUnion)(lengths.map(n => Some(content(n)))*)
  }

  test("long values of a user's own encoder") {
    def notes(values: Seq[AnyRef]) = values.map(value => Note(7, Custom(value), List(Custom(value), Custom(values.last)), 9L))
    // A Utf8 can have an array that is longer than the text.
    val texts = lengths.flatMap(n => Seq("x" * n, new Utf8("x" * n), new Utf8("y" * 6000).setByteLength(n)))
    streamsLikeGenericPath(noteEncoder, noteSchema(SchemaBuilder.builder.stringType))(notes(texts)*)
    streamsLikeGenericPath(noteEncoder, noteSchema(bytes))(notes(lengths.map(slice) ++ lengths.map(start))*)
  }

  test("long fixed values of a user's own encoder, one of them too short") {
    def fixed(size: Int) = Schema.createFixed("Hash", null, null, size)
    def note(size: Int) = Note(7, Custom(new GenericData.Fixed(fixed(size), content(size))), Nil, 9L)
    // The short value fails in Avro's generic writer, after the first bytes of its record.
    for (size <- Seq(600, 3000)) streamsLikeGenericPath(noteEncoder, noteSchema(fixed(size)))(note(size), note(size - 80), note(size))
  }

  test("a list of a user's own encoder may reuse one buffer for its items") {
    for (length <- lengths)
      streamsLikeGenericPath(summon[Encoder[Custom]], Schema.createArray(bytes))(Custom(new ReusedBuffer(length)))
  }

  private val threads = ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]

  private def allocated(body: => Any): Long = {
    val before = threads.getCurrentThreadAllocatedBytes
    body
    threads.getCurrentThreadAllocatedBytes - before
  }

  private def oneMessage[T](encoder: Encoder[T], schema: Schema, value: T): Long = allocated {
    val stream = AvroOutputStream.binary[T](schema, encoder).to(OutputStream.nullOutputStream()).build()
    stream.write(value)
    stream.close()
  }

  test("a long value costs no copy of its own") {
    assume(threads.isThreadAllocatedMemorySupported)
    val million = 1_000_000
    val array = content(million)
    val text = Custom(new Utf8("x" * million))
    // The first call of each also loads classes.
    (1 to 2).foreach { _ =>
      oneMessage(Encoder[Array[Byte]], bytes, array) should be < million / 2L
      oneMessage(Encoder[ByteBuffer], bytes, ByteBuffer.wrap(array)) should be < million / 2L
      oneMessage(summon[Encoder[Custom]], SchemaBuilder.builder.stringType, text) should be < million / 2L
      // One copy: the result.
      allocated(DirectStreamWriter.prepare(Encoder[Array[Byte]], bytes).toBytes(array)) should be < million * 3 / 2L
    }
  }

  test("a stream that waits does not keep its last record") {
    val writer = DirectStreamWriter.prepare(Encoder[String], SchemaBuilder.builder.stringType)
    val field = writer.getClass.getDeclaredField("idle")
    field.setAccessible(true)
    writer.writeBinary("x" * 5000, EncoderFactory.get().binaryEncoder(OutputStream.nullOutputStream(), null))
    field.get(writer).asInstanceOf[ScratchEncoder].size shouldBe 0
  }

  test("a stream makes one scratch array for all its records") {
    assume(threads.isThreadAllocatedMemorySupported)
    val stream = AvroOutputStream.binary[Array[Byte]](bytes, Encoder[Array[Byte]]).to(OutputStream.nullOutputStream()).build()
    val record = content(100)
    def records(): Unit = (1 to 1000).foreach(_ => stream.write(record))
    records()
    // The loop boxes its counter. A scratch array per record would take far more.
    allocated(records()) should be < 50_000L
  }
}
