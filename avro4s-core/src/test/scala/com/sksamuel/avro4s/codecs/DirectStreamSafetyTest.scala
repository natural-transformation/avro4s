package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroDataOutputStream, AvroOutputStream, AvroSchema, Encoder, SchemaFor}
import org.apache.avro.Schema
import org.apache.avro.file.{DataFileReader, DataFileWriter, SeekableByteArrayInput}
import org.apache.avro.generic.{GenericDatumReader, GenericDatumWriter, GenericRecord}
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite

import java.io.{ByteArrayOutputStream, IOException}
import java.nio.ByteBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Try

object DirectStreamSafetyTest {

  /** What encoding this value does: "ok", or throws `error` in the phase "encode" or "write". */
  final case class Command(phase: String, error: Throwable)
  final case class Step(id: Int, command: Command)
  final case class Payload(id: Int, bytes: ByteBuffer, text: String)

  /** A generic string value that Avro's generic writer cannot write. */
  final class Unwritable(error: Throwable) extends CharSequence {
    def length(): Int = 1
    def charAt(index: Int): Char = 'x'
    def subSequence(start: Int, end: Int): CharSequence = this
    override def toString: String = throw error
  }

  given SchemaFor[Command] = SchemaFor[String].forType[Command]
  val stepSchema: Schema = AvroSchema[Step]

  /** A custom encoder has no direct writer, so a stream writes its value with Avro's generic writer. */
  val stepEncoder: Encoder[Step] = {
    given Encoder[Command] = new Encoder[Command] {
      def encode(schema: Schema): Command => AnyRef = command => command.phase match {
        case "encode" => throw command.error
        case "write" => new Unwritable(command.error)
        case ok => new Utf8(ok)
      }
    }
    Encoder[Step]
  }

  final case class Text(value: String)
  final case class Note(id: Int, text: Text)
  given SchemaFor[Text] = SchemaFor[String].forType[Text]
  val noteSchema: Schema = AvroSchema[Note]

  /** An encoder that calls `onEncode` while a note is half encoded: after its id, before its text. */
  def noteEncoder(onEncode: String => Unit): Encoder[Note] = {
    given Encoder[Text] = Encoder[String].contramap[Text] { text => onEncode(text.value); text.value }
    Encoder[Note]
  }
}

/** Failing and nested writes on one stream, and the public writer of a data stream. */
class DirectStreamSafetyTest extends AnyFunSuite with StreamParity {
  import DirectStreamSafetyTest.*

  private val stepsSchema = Schema.createArray(stepSchema)
  private val stepsEncoder = {
    given Encoder[Step] = stepEncoder
    Encoder[List[Step]]
  }

  private val errors: List[Throwable] = List(
    new IllegalStateException("runtime"), new IOException("io"), new Exception("checked"), new LinkageError("error"))

  private def ok(id: Int): Step = Step(id, Command("ok", null))
  private def failing(id: Int, phase: String, error: Throwable): Step = Step(id, Command(phase, error))

  private def describe(error: Throwable): String =
    if (error == null) "nothing" else s"${error.getClass.getName}(${error.getMessage}) caused by ${describe(error.getCause)}"

  private def outcome(write: => Any): String =
    try { write; "written" } catch { case e: Throwable => describe(e) }

  private def dataStream[T](schema: Schema, encoder: Encoder[T], out: ByteArrayOutputStream): AvroOutputStream[T] =
    AvroOutputStream.data[T](schema, encoder).to(out).build()

  private def readData(bytes: Array[Byte]): List[GenericRecord] = {
    val reader = new DataFileReader[GenericRecord](new SeekableByteArrayInput(bytes), new GenericDatumReader[GenericRecord]())
    try reader.iterator.asScala.toList finally reader.close()
  }

  private def readBinary(schema: Schema, bytes: Array[Byte]): List[GenericRecord] = {
    val decoder = DecoderFactory.get().binaryDecoder(bytes, null)
    val reader = new GenericDatumReader[GenericRecord](schema)
    List.unfold(decoder)(d => Option.when(!d.isEnd)((reader.read(null, d), d)))
  }

  test("after every kind of failure a binary stream holds the bytes of the generic path") {
    // A record that fails in the generic writer keeps its first bytes, on both paths. The
    // record after it fails in an encoder, and none of its bytes may reach the stream.
    val steps = for {
      (writeError, i) <- errors.zipWithIndex
      (encodeError, j) <- errors.zipWithIndex
      step <- List(failing(1000 + i, "write", writeError), failing(2000 + j, "encode", encodeError), ok(10 * i + j))
    } yield step

    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Step](stepSchema, stepEncoder).to(out).build()
    val direct = steps.map(step => outcome(stream.write(step)))
    stream.close()

    val expected = new ByteArrayOutputStream()
    val encoder = EncoderFactory.get().binaryEncoder(expected, null)
    val writer = new GenericDatumWriter[Any](stepSchema)
    val encode = stepEncoder.encode(stepSchema)
    val generic = steps.map(step => outcome(writer.write(encode(step), encoder)))
    encoder.flush()

    direct shouldBe generic
    out.toByteArray shouldBe expected.toByteArray
  }

  test("an encoder error after a generic writer error leaves no prefix before the next record") {
    val schema = AvroSchema[Payload]
    val encoder = Encoder[Payload]
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary(schema, encoder).to(out).build()
    // The null buffer fails in Avro's writer. The null text fails earlier on the
    // generic path, while preparing the record, before any bytes can be written.
    intercept[NullPointerException](stream.write(Payload(42, null, null)))
    stream.write(Payload(1, ByteBuffer.allocate(0), ""))
    stream.close()
    val records = readBinary(schema, out.toByteArray)
    records.map(_.get("id")) shouldBe List(1)
    records.head.get("bytes") shouldBe ByteBuffer.allocate(0)
  }

  test("a later encoder failure wins over a writer failure within the same array") {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary(stepsSchema, stepsEncoder).to(out).build()
    for (writerError <- errors) {
      val encoderError = new IOException("cannot encode")
      val steps = List(failing(1, "write", writerError), failing(2, "encode", encoderError))
      intercept[IOException](stream.write(steps)) should be theSameInstanceAs encoderError
    }
    stream.close()
    out.size() shouldBe 0
  }

  test("only the long values before a writer failure contribute to the partial record") {
    val long = Step(1, Command("x" * 2048, null))
    val bad = failing(2, "write", new IOException("cannot write"))
    streamsLikeGenericPath(stepsEncoder, stepsSchema)(List(long, bad, long), List(ok(1), bad, long), List(ok(3)))
  }

  test("a data stream wraps exactly the errors that DataFileWriter.append wraps") {
    for (phase <- List("encode", "write"); error <- errors) {
      val step = failing(1, phase, error)
      val file = new DataFileWriter[Any](new GenericDatumWriter[Any](stepSchema)).create(stepSchema, new ByteArrayOutputStream())
      val encode = stepEncoder.encode(stepSchema)
      val generic = outcome(file.append(encode(step)))
      outcome(dataStream(stepSchema, stepEncoder, new ByteArrayOutputStream()).write(step)) shouldBe generic
      // An error of an encoder, or one that append does not catch, is not wrapped.
      val wrapped = phase == "write" && (error.isInstanceOf[RuntimeException] || error.isInstanceOf[IOException])
      generic.startsWith(classOf[DataFileWriter.AppendWriteException].getName) shouldBe wrapped
    }
  }

  test("a data stream leaves out the record that failed, and keeps working") {
    val failures = errors.map(failing(2, "encode", _)) ++ errors.take(2).map(failing(2, "write", _))
    val out = new ByteArrayOutputStream()
    val stream = dataStream(stepSchema, stepEncoder, out)
    for (failure <- failures) {
      stream.write(ok(1))
      outcome(stream.write(failure)) should not be "written"
      stream.write(ok(3))
    }
    stream.close()
    readData(out.toByteArray).map(_.get("id")) shouldBe failures.flatMap(_ => List(1, 3))
  }

  /** Writes notes with an encoder that writes more notes to the same stream while it encodes. */
  private def writeNested(open: Encoder[Note] => AvroOutputStream[Note]): Unit = {
    var stream: AvroOutputStream[Note] = null
    stream = open(noteEncoder {
      case "audited" => stream.write(Note(90, Text("audit")))
      case "audited twice" => stream.write(Note(91, Text("audit"))); stream.write(Note(92, Text("audit")))
      // The nested write fails, and the outer note does not mind.
      case "guarded" => Try(stream.write(Note(93, Text("refused"))))
      case "refused" => throw new IllegalStateException("refused")
      case _ => ()
    })
    List("plain", "audited", "audited twice", "guarded", "last").zipWithIndex
      .foreach((text, id) => stream.write(Note(id, Text(text))))
    stream.close()
  }

  // A nested note is complete before the note that caused it, so it comes first.
  private val nestedNotes = List("0 plain", "90 audit", "1 audited", "91 audit", "92 audit", "2 audited twice", "3 guarded", "4 last")

  private def notes(records: List[GenericRecord]): List[String] = records.map(r => s"${r.get("id")} ${r.get("text")}")

  test("an encoder may write to its own binary stream while it encodes") {
    val out = new ByteArrayOutputStream()
    writeNested(encoder => AvroOutputStream.binary[Note](noteSchema, encoder).to(out).build())
    notes(readBinary(noteSchema, out.toByteArray)) shouldBe nestedNotes
  }

  test("an encoder may write to its own data stream while it encodes") {
    val out = new ByteArrayOutputStream()
    writeNested(encoder => dataStream(noteSchema, encoder, out))
    notes(readData(out.toByteArray)) shouldBe nestedNotes
  }

  test("generic records can be appended to the public writer of a data stream") {
    val encoder = noteEncoder(_ => ())
    val out = new ByteArrayOutputStream()
    val stream = dataStream(noteSchema, encoder, out).asInstanceOf[AvroDataOutputStream[Note]]
    stream.write(Note(1, Text("written")))
    stream.writer.asInstanceOf[DataFileWriter[Any]].append(encoder.encode(noteSchema)(Note(2, Text("appended"))))
    stream.write(Note(3, Text("written")))
    stream.close()
    notes(readData(out.toByteArray)) shouldBe List("1 written", "2 appended", "3 written")
  }
}
