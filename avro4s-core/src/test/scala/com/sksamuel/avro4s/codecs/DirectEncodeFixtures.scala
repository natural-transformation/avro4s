package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroFixed, AvroName, AvroSchema, AvroTransient, Encoder, ScratchEncoder}
import org.apache.avro.Schema
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.io.EncoderFactory
import org.apache.avro.util.Utf8

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.sql.Timestamp
import java.time.{Instant, LocalDate, LocalDateTime, LocalTime, OffsetDateTime, ZoneOffset}
import java.util.UUID

/**
  * Types and derived codecs for the direct-encoding tests. Every derived summon expands
  * the whole derivation inline, so each one lives in its own val here.
  */
object DirectEncodeFixtures {

  sealed trait Shape
  final case class Circle(radius: Double) extends Shape
  final case class Square(side: Int, label: String) extends Shape

  sealed trait Color
  case object Red extends Color
  case object Green extends Color
  case object Blue extends Color

  enum Planet:
    case Mercury, Venus, Earth

  final case class Prims(i: Int, l: Long, s: Short, b: Byte, d: Double, f: Float, flag: Boolean)
  final case class Strings(plain: String, utf8: Utf8, chars: CharSequence)
  final case class Inner(x: Int, name: String)
  final case class Outer(inner: Inner, maybe: Option[Inner], list: List[Inner], maybeName: Option[String])
  final case class Colls(list: List[String], vector: Vector[Int], seq: Seq[Long], set: Set[String],
                         array: Array[Double], nested: List[List[Int]], records: Vector[Inner])
  final case class Maps(ints: Map[String, Int], options: Map[String, Option[String]], records: Map[String, Inner])
  final case class Logical(uuid: UUID, decimal: BigDecimal, instant: Instant, date: LocalDate, time: LocalTime,
                           dateTime: LocalDateTime, offset: OffsetDateTime, timestamp: Timestamp, sqlDate: java.sql.Date)
  final case class Bytes(array: Array[Byte], buffer: ByteBuffer, list: List[Byte], vector: Vector[Byte])
  final case class Fixed(@AvroFixed(8) code: String, other: Int)
  final case class Eithers(simple: Either[String, Int], records: Either[Inner, Circle], maybe: Option[Either[String, Long]])
  final case class Tuples(t2: (Int, String), t3: (String, Long, Boolean), t4: (Int, Int, Int, String), t5: (String, Int, Long, Double, Boolean))
  final case class Annotated(@AvroName("renamed") original: String, @AvroTransient skipped: Int = 0, kept: Long)
  final case class Unions(shape: Shape, color: Color, planet: Planet, maybeShape: Option[Shape], maybeColor: Option[Color],
                          shapes: List[Shape])
  // Value classes have no Encoder in this version: Magnolia cannot derive one
  // ("not a generic product because it is a value class"), so there is nothing to test.
  // Recursive case classes have no derived Encoder in this version either (the
  // derivation of Encoder[Option[Self]] fails at compile time), so they are not tested.

  val primsSchema: Schema = AvroSchema[Prims]
  val primsEncoder: Encoder[Prims] = Encoder[Prims]
  val stringsSchema: Schema = AvroSchema[Strings]
  val stringsEncoder: Encoder[Strings] = Encoder[Strings]
  val outerSchema: Schema = AvroSchema[Outer]
  val outerEncoder: Encoder[Outer] = Encoder[Outer]
  val innerSchema: Schema = AvroSchema[Inner]
  val innerEncoder: Encoder[Inner] = Encoder[Inner]
  val collsSchema: Schema = AvroSchema[Colls]
  val collsEncoder: Encoder[Colls] = Encoder[Colls]
  val mapsSchema: Schema = AvroSchema[Maps]
  val mapsEncoder: Encoder[Maps] = Encoder[Maps]
  val logicalSchema: Schema = AvroSchema[Logical]
  val logicalEncoder: Encoder[Logical] = Encoder[Logical]
  val bytesSchema: Schema = AvroSchema[Bytes]
  val bytesEncoder: Encoder[Bytes] = Encoder[Bytes]
  val fixedSchema: Schema = AvroSchema[Fixed]
  val fixedEncoder: Encoder[Fixed] = Encoder[Fixed]
  val eithersSchema: Schema = AvroSchema[Eithers]
  val eithersEncoder: Encoder[Eithers] = Encoder[Eithers]
  val tuplesSchema: Schema = AvroSchema[Tuples]
  val tuplesEncoder: Encoder[Tuples] = Encoder[Tuples]
  val annotatedSchema: Schema = AvroSchema[Annotated]
  val annotatedEncoder: Encoder[Annotated] = Encoder[Annotated]
  val unionsSchema: Schema = AvroSchema[Unions]
  val unionsEncoder: Encoder[Unions] = Encoder[Unions]

  // Option[Int] with a [null, long] union: encode works, Avro's generic writer fails.
  final case class Holder(first: Int, value: Option[Int])
  val holderSchema: Schema = org.apache.avro.SchemaBuilder.record("Holder").fields()
    .requiredInt("first").name("value").`type`(org.apache.avro.SchemaBuilder.unionOf.nullType.and.longType.endUnion).noDefault().endRecord()
  val holderEncoder: Encoder[Holder] = Encoder[Holder]

  val inner: Inner = Inner(1001, "inner")

  /** The generic path: build the generic value, then write it with Avro's generic writer. */
  def genericBytes[T](encoder: Encoder[T], schema: Schema, value: T): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(out, null)
    new GenericDatumWriter[Any](schema).write(encoder.encode(schema)(value), binary)
    binary.flush()
    out.toByteArray
  }

  /** The direct path, through a scratch encoder as the streams use it. */
  def directBytes[T](encoder: Encoder[T], schema: Schema, value: T): Array[Byte] = {
    val scratch = new ScratchEncoder(4)
    encoder.directWriter(schema).write(value, scratch)
    val out = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(out, null)
    scratch.copyTo(binary)
    binary.flush()
    out.toByteArray
  }

  /** The direct path, straight into Avro's own buffered binary encoder. */
  def directBufferedBytes[T](encoder: Encoder[T], schema: Schema, value: T): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(out, null)
    encoder.directWriter(schema).write(value, binary)
    binary.flush()
    out.toByteArray
  }

  /** A copy of a record schema with its fields in reverse order. */
  def reversedFields(schema: Schema): Schema = {
    import scala.jdk.CollectionConverters.*
    val fields = schema.getFields.asScala.reverse.map(f => new Schema.Field(f, f.schema())).asJava
    Schema.createRecord(schema.getName, schema.getDoc, schema.getNamespace, schema.isError, fields)
  }

  val strings: Seq[String] = Seq(
    "", "a", "plain ascii", "x" * 63, "y" * 64, "z" * 5000,
    "café über", "日本語", "emoji 😀 pair", "lone \ud800 surrogate", "trailing \udc00",
    "\u0000 nul", "\u007f\u0080 edges")

  val now: Instant = Instant.ofEpochSecond(1765200000L, 123456789L)
}
