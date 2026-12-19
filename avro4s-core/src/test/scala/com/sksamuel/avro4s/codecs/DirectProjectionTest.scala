package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Using

object DirectProjectionTest {
  case class Row(id: Long, label: String, active: Boolean)
  case class Leaves(b: Byte, s: Short, i: Int, l: Long, f: Float, d: Double, ok: Boolean,
                    text: String, bytes: Array[Byte], buffer: ByteBuffer)
  var constructed = 0
  case class Strict(id: Int) {
    constructed += 1
    if (id == -2) throw new LinkageError("negative linkage")
    require(id >= 0, "negative id")
  }
  case class Empty()
  sealed trait Shape
  final case class Circle(id: Long, label: String) extends Shape
}

class DirectProjectionTest extends AnyFunSuite with Matchers {
  import DirectProjectionTest.*

  private val builtInLong = Decoder[Long]

  private def wider(reader: Schema, before: Int = 1, between: Int = 1, after: Int = 1): Schema = {
    val schema = Schema.createRecord(reader.getName, null, reader.getNamespace, false)
    var count = 0
    def omitted(n: Int) = List.fill(n) {
      count += 1
      new Schema.Field(s"omitted$count", Schema.create(Schema.Type.STRING))
    }
    val fields = reader.getFields.asScala.toList.map(f => new Schema.Field(f.name, f.schema))
    schema.setFields((omitted(before) ++ fields.take(1) ++ omitted(between) ++ fields.drop(1) ++ omitted(after)).asJava)
    schema
  }

  private def record(schema: Schema, values: (String, Any)*): GenericData.Record = {
    val record = new GenericData.Record(schema)
    schema.getFields.asScala.filter(_.name.startsWith("omitted")).foreach(f => record.put(f.name, "discarded"))
    values.foreach((name, value) => record.put(name, value))
    record
  }

  private def binary(schema: Schema, values: GenericData.Record*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val encoder = EncoderFactory.get().binaryEncoder(out, null)
    val writer = new GenericDatumWriter[GenericData.Record](schema)
    values.foreach(writer.write(_, encoder))
    encoder.flush()
    out.toByteArray
  }

  private def data(schema: Schema, values: GenericData.Record*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[GenericData.Record](new GenericDatumWriter[GenericData.Record](schema)).create(schema, out)
    values.foreach(writer.append)
    writer.close()
    out.toByteArray
  }

  test("only plain built-in leaf projections select a direct reader") {
    val decoder = Decoder[Row]
    val reader = AvroSchema[Row]
    DirectStreamReading.prepare(decoder, wider(reader), reader) should not be null
    def modified(edit: Schema => Unit): Schema = {
      val copy = new Schema.Parser().parse(reader.toString)
      edit(copy)
      copy
    }
    val alias = modified(_.getField("id").addAlias("old"))
    DirectStreamReading.prepare(decoder, wider(alias), alias) shouldBe null
    val namedAlias = modified(_.addAlias("OldRow"))
    DirectStreamReading.prepare(decoder, wider(namedAlias), namedAlias) shouldBe null
    val logical = modified(s => new org.apache.avro.LogicalType("projection-test").addToSchema(s.getField("label").schema))
    DirectStreamReading.prepare(decoder, wider(logical), logical) shouldBe null
    val defaulted = new Schema.Parser().parse(reader.toString.replace("\"type\":\"long\"", "\"type\":\"long\",\"default\":0"))
    DirectStreamReading.prepare(decoder, wider(defaulted), defaulted) shouldBe null
    val reordered = Schema.createRecord(reader.getName, null, reader.getNamespace, false)
    reordered.setFields(reader.getFields.asScala.reverse.map(f => new Schema.Field(f.name, f.schema)).asJava)
    DirectStreamReading.prepare(decoder, wider(reordered), reordered) shouldBe null
    val promoted = Schema.createRecord(reader.getName, null, reader.getNamespace, false)
    promoted.setFields(wider(reader).getFields.asScala.map(f =>
      new Schema.Field(f.name, if (f.name == "id") Schema.create(Schema.Type.INT) else f.schema)).asJava)
    DirectStreamReading.prepare(decoder, promoted, reader) shouldBe null
  }

  test("a custom leaf decoder keeps the generic path without being prepared during eligibility checks") {
    val reader = AvroSchema[Row]
    val writer = wider(reader)
    var prepared = 0
    val original = builtInLong
    given Decoder[Long] = new Decoder[Long] {
      def decode(schema: Schema): Any => Long = {
        schema should be theSameInstanceAs reader.getField("id").schema
        prepared += 1
        original.decode(schema)
      }
      override def directReader(schema: Schema): DirectReader[Long] = fail("custom leaf was prepared directly")
    }
    val decoder = Decoder[Row]
    DirectStreamReading.prepare(decoder, writer, reader) shouldBe null
    prepared shouldBe 0
    val bytes = binary(writer, record(writer, "id" -> 7L, "label" -> "x", "active" -> true))
    Using.resource(AvroInputStream.binary[Row](using decoder).from(bytes).build(writer, reader))(
      _.iterator.next()) shouldBe Row(7L, "x", true)
    prepared shouldBe 1
  }

  test("every accepted leaf decoder matches generic projection, including bytes and fixed") {
    for (fixed <- List(false, true)) {
      val ordinary = AvroSchema[Leaves]
      val reader = Schema.createRecord(ordinary.getName, null, ordinary.getNamespace, false)
      reader.setFields(ordinary.getFields.asScala.map { f =>
        val schema = if (fixed && (f.name == "bytes" || f.name == "buffer"))
          Schema.createFixed(s"${f.name}Fixed", null, ordinary.getNamespace, 3) else f.schema
        new Schema.Field(f.name, schema)
      }.asJava)
      val writer = wider(reader)
      def bytes(name: String): Any = if (fixed) new GenericData.Fixed(reader.getField(name).schema, Array[Byte](1, 2, 3))
        else ByteBuffer.wrap(Array[Byte](1, 2, 3))
      val value = record(writer, "b" -> 257, "s" -> 65539, "i" -> Int.MinValue, "l" -> Long.MaxValue,
        "f" -> Float.NaN, "d" -> Double.NegativeInfinity, "ok" -> true, "text" -> "é日本",
        "bytes" -> bytes("bytes"), "buffer" -> bytes("buffer"))
      val payload = binary(writer, value)
      val decoder = Decoder[Leaves]
      DirectStreamReading.prepare(decoder, writer, reader) should not be null
      val generic = new GenericDatumReader[Any](writer, reader).read(null, DecoderFactory.get().binaryDecoder(payload, null))
      val expected = decoder.decode(reader)(generic)
      val actual = Using.resource(AvroInputStream.binary[Leaves](using decoder).from(payload).build(writer, reader))(
        _.iterator.next())
      DirectDecodeSupport.normalize(actual) shouldBe DirectDecodeSupport.normalize(expected)
    }
  }

  test("fatal constructor errors also leave the projected input at a record boundary") {
    val reader = AvroSchema[Strict]
    val writer = wider(reader)
    val records = List(-2, 3).map(i => record(writer, "id" -> i))
    Using.resource(AvroInputStream.binary[Strict].from(binary(writer, records*)).build(writer, reader)) { stream =>
      val values = stream.iterator
      intercept[LinkageError](values.next()).getMessage shouldBe "negative linkage"
      values.next().id shouldBe 3
      values.hasNext shouldBe false
    }
    Using.resource(AvroInputStream.data[Strict].from(data(writer, records*)).buildWithReaderSchema(reader)) { stream =>
      val values = stream.iterator
      intercept[LinkageError](values.next()).getMessage shouldBe "negative linkage"
      values.next().id shouldBe 3
      values.hasNext shouldBe false
    }
  }

  test("projection reads kept fields in order across leading, middle and trailing omitted fields") {
    val reader = AvroSchema[Row]
    for (counts <- List((0, 0, 1), (1, 0, 0), (0, 3, 0), (3, 2, 4))) {
      val writer = wider(reader, counts._1, counts._2, counts._3)
      val rows = (1 to 5).map(i => Row(i.toLong, s"row-$i", i % 2 == 0))
      val records = rows.map(r => record(writer, "id" -> r.id, "label" -> r.label, "active" -> r.active))
      Using.resource(AvroInputStream.binary[Row].from(binary(writer, records*)).build(writer, reader))(
        _.iterator.toList) shouldBe rows
      Using.resource(AvroInputStream.data[Row].from(data(writer, records*)).buildWithReaderSchema(reader))(
        _.iterator.toList) shouldBe rows
    }
  }

  test("a projection with no retained fields consumes every writer record") {
    val reader = AvroSchema[Empty]
    val writer = wider(reader)
    val records = List.fill(3)(record(writer))
    Using.resource(AvroInputStream.binary[Empty].from(binary(writer, records*)).build(writer, reader))(
      _.iterator.toList) shouldBe List.fill(3)(Empty())
  }

  test("constructor failures consume the record and leave later records readable") {
    val reader = AvroSchema[Strict]
    val writer = wider(reader)
    val records = List(-1, 2).map(i => record(writer, "id" -> i))
    constructed = 0
    Using.resource(AvroInputStream.binary[Strict].from(binary(writer, records*)).build(writer, reader)) { stream =>
      val values = stream.iterator
      intercept[IllegalArgumentException](values.next()).getMessage should include("negative id")
      values.next().id shouldBe 2
      values.hasNext shouldBe false
    }
    constructed shouldBe 2
    Using.resource(AvroInputStream.data[Strict].from(data(writer, records*)).buildWithReaderSchema(reader)) { stream =>
      val outcomes = stream.tryIterator.toList
      outcomes.head.isFailure shouldBe true
      outcomes(1).get.id shouldBe 2
    }
  }

  test("truncated trailing discarded data fails before running the constructor") {
    val reader = AvroSchema[Strict]
    val writer = wider(reader, 0, 0, 1)
    val bytes = binary(writer, record(writer, "id" -> 1)).dropRight(2)
    constructed = 0
    Using.resource(AvroInputStream.binary[Strict].from(bytes).build(writer, reader)) { stream =>
      intercept[java.io.EOFException](stream.iterator.next())
    }
    constructed shouldBe 0
  }

  test("custom decoders are prepared with the reader schema and keep generic projected values") {
    val reader = AvroSchema[Row]
    val writer = wider(reader)
    var preparations = 0
    val derived = Decoder[Row]
    val custom = new Decoder[Row] {
      def decode(schema: Schema): Any => Row = {
        schema should be theSameInstanceAs reader
        preparations += 1
        val decode = derived.decode(schema)
        value => {
          value.asInstanceOf[GenericData.Record].getSchema should be theSameInstanceAs reader
          decode(value)
        }
      }
      override def directReader(schema: Schema): DirectReader[Row] = fail("custom direct reader must not read writer bytes as reader layout")
    }
    val bytes = binary(writer, record(writer, "id" -> 1L, "label" -> "x", "active" -> true))
    Using.resource(AvroInputStream.binary[Row](using custom).from(bytes).build(writer, reader))(
      _.iterator.next()) shouldBe Row(1L, "x", true)
    preparations shouldBe 1
  }

  test("omitted enum values use Avro skip semantics instead of validating their symbol index") {
    val reader = AvroSchema[Strict]
    val writer = Schema.createRecord(reader.getName, null, reader.getNamespace, false)
    writer.setFields(java.util.List.of(new Schema.Field("omitted", SchemaBuilder.enumeration("Dropped").symbols("Only")),
      new Schema.Field("id", Schema.create(Schema.Type.INT))))
    val out = new ByteArrayOutputStream()
    val encoder = EncoderFactory.get().binaryEncoder(out, null)
    encoder.writeEnum(99)
    encoder.writeInt(7)
    encoder.flush()
    val bytes = out.toByteArray
    new GenericDatumReader[Any](writer, reader).read(null, DecoderFactory.get().binaryDecoder(bytes, null))
      .asInstanceOf[GenericData.Record].get("id").asInstanceOf[Int] shouldBe 7
    Using.resource(AvroInputStream.binary[Strict].from(bytes).build(writer, reader))(_.iterator.next().id) shouldBe 7
  }

  test("a sealed trait with one subtype keeps the direct paths and the projection of its bare record") {
    val schema = AvroSchema[Shape]
    schema shouldBe AvroSchema[Circle]
    Decoder[Shape].directReader(schema).getClass shouldBe Decoder[Circle].directReader(schema).getClass
    Encoder[Shape].directWriter(schema).getClass shouldBe Encoder[Circle].directWriter(schema).getClass
    // Its writer names its branch, so an Option or an Either around it stays direct too.
    val union = Schema.createUnion(Schema.create(Schema.Type.NULL), schema)
    val out = new ByteArrayOutputStream()
    val encoder = EncoderFactory.get().directBinaryEncoder(out, null)
    Encoder[Shape].directWriter(schema).writeInUnion(Circle(7L, "a"), union, encoder) shouldBe true
    out.toByteArray.toSeq shouldBe Seq[Byte](2, 14, 2, 'a')

    val writer = wider(schema)
    DirectStreamReading.prepare(Decoder[Shape], writer, schema).getClass shouldBe
      DirectStreamReading.prepare(Decoder[Circle], writer, schema).getClass
    val shapes = List(Circle(1L, "a"), Circle(2L, "b"))
    val records = shapes.map(c => record(writer, "id" -> c.id, "label" -> c.label))
    Using.resource(AvroInputStream.binary[Shape].from(binary(writer, records*)).build(writer, schema))(
      _.iterator.toList) shouldBe shapes
    Using.resource(AvroInputStream.data[Shape].from(data(writer, records*)).buildWithReaderSchema(schema))(
      _.iterator.toList) shouldBe shapes
  }

  test("a supplied union of the one subtype is read and written directly too") {
    // These codecs of a field cannot take the generic path, so nothing around them may take it either.
    given Decoder[Long] = new Decoder[Long] {
      def decode(schema: Schema): Any => Long = fail("read on the generic path")
      override def directReader(schema: Schema): DirectReader[Long] = _.readLong()
    }
    given Encoder[Long] = new Encoder[Long] {
      def encode(schema: Schema): Long => AnyRef = fail("written on the generic path")
      override def directWriter(schema: Schema): DirectWriter[Long] = (value, out) => out.writeLong(value)
    }
    val schema = Schema.createUnion(AvroSchema[Shape])
    val bytes = Array[Byte](0, 14, 2, 'a')
    val out = new ByteArrayOutputStream()
    val encoder = EncoderFactory.get().directBinaryEncoder(out, null)
    Encoder.derived[Shape].directWriter(schema).write(Circle(7L, "a"), encoder)
    out.toByteArray shouldBe bytes
    Decoder.derived[Shape].directReader(schema).read(DecoderFactory.get().binaryDecoder(bytes, null)) shouldBe Circle(7L, "a")
  }

  test("a union of the one subtype, and a custom decoder of it, have no projection") {
    val schema = AvroSchema[Shape]
    val writer = wider(schema)
    def none(decoder: Decoder[Shape], written: Schema, read: Schema) =
      DirectStreamReading.prepare(decoder, written, read) shouldBe null
    none(Decoder[Shape], Schema.createUnion(writer), schema)
    none(Decoder[Shape], Schema.createUnion(schema), schema)
    none(Decoder[Shape], Schema.createUnion(writer), Schema.createUnion(schema))
    // Avro resolves it, index and extra fields included.
    val wide = Schema.createUnion(writer)
    val bytes = Array[Byte](0) ++ binary(writer, record(writer, "id" -> 1L, "label" -> "a"))
    for (reader <- List(schema, Schema.createUnion(schema)))
      Using.resource(AvroInputStream.binary[Shape].from(bytes ++ bytes).build(wide, reader))(
        _.iterator.toList) shouldBe List.fill(2)(Circle(1L, "a"))
    val mapped = Decoder[Circle].map(identity)
    val strict = Decoder[Circle].strict
    for (custom <- List(mapped, strict)) {
      given Decoder[Circle] = custom
      none(Decoder.derived[Shape], writer, schema)
    }
    none(Decoder[Shape].strict, writer, schema)
    none(new Decoder.Delegating(Decoder[Shape]) {}, writer, schema)
  }
}
