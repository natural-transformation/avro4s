package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.DecoderFactory
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Prop.forAll

import java.io.{ByteArrayOutputStream, EOFException}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

object DirectProjectionProperties extends Properties("Direct record projection") {
  import DirectProjectionTest.{Leaves, Row}
  import DirectDecodeSupport.{binaryOf, rawBytes, recordOf}

  private val reader = AvroSchema[Row]
  private val decoder = Decoder[Row]
  private val text = Gen.listOf(Gen.oneOf("a", "0", "é", "日", "😀", "\u0000")).map(_.mkString)
  private val row = for {
    id <- arbitrary[Long]
    label <- Gen.resize(24, text)
    active <- arbitrary[Boolean]
  } yield Row(id, label, active)

  private val long = Schema.create(Schema.Type.LONG)
  private val string = Schema.create(Schema.Type.STRING)
  private val discard = Vector(
    Schema.createArray(long),
    Schema.createMap(string),
    Schema.createUnion(Schema.create(Schema.Type.NULL), string),
    Schema.create(Schema.Type.BYTES),
    Schema.createFixed("Dropped", null, "projection", 8),
    Schema.createRecord("Nested", null, "projection", false, java.util.List.of(new Schema.Field("x", long)))
  )

  private def omitted(schema: Schema, r: Row): AnyRef = schema.getType match {
    case Schema.Type.ARRAY => r.label.indices.map(i => Long.box(r.id + i)).toList.asJava
    case Schema.Type.MAP => Map(r.label -> r.id.toString).asJava
    case Schema.Type.UNION => if (r.active) r.label else null
    case Schema.Type.BYTES => ByteBuffer.wrap(r.label.getBytes(UTF_8))
    case Schema.Type.FIXED => new GenericData.Fixed(schema, ByteBuffer.allocate(8).putLong(r.id).array())
    case Schema.Type.RECORD => recordOf(schema, "x" -> r.id)
    case other => throw new IllegalArgumentException(other.toString)
  }

  private def wider(gaps: List[(Int, Int)]): Schema = {
    val fields = reader.getFields.asScala.toList
    val slots = gaps.zipWithIndex.groupBy(entry => Math.floorMod(entry._1._1, fields.size + 1))
    val expanded = (0 to fields.size).flatMap { gap =>
      val dropped = slots.getOrElse(gap, Nil).map { case ((_, kind), index) =>
        new Schema.Field(s"drop$index", discard(Math.floorMod(kind, discard.size)))
      }
      dropped ++ fields.lift(gap).map(f => new Schema.Field(f.name, f.schema))
    }
    Schema.createRecord(reader.getName, null, reader.getNamespace, false, expanded.asJava)
  }

  private def populate(schema: Schema, r: Row): GenericData.Record = {
    val record = recordOf(schema, "id" -> r.id, "label" -> r.label, "active" -> r.active)
    schema.getFields.asScala.filter(_.name.startsWith("drop")).foreach { field =>
      record.put(field.name, omitted(field.schema, r))
    }
    record
  }

  private def container(schema: Schema, records: List[GenericData.Record]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter(new GenericDatumWriter[GenericData.Record](schema))
    Using.resource(writer.create(schema, out)) { file =>
      records.foreach { r =>
        file.append(r)
        file.sync()
      }
    }
    out.toByteArray
  }

  private val gap = for {
    slot <- Gen.choose(0, 3)
    kind <- Gen.choose(0, discard.size - 1)
  } yield (slot, kind)

  property("skipping mixed fields at every boundary agrees with Avro across rows and file blocks") =
    forAll(gap, Gen.resize(7, Gen.listOf(gap)), row, row, row) { (first, rest, a, b, c) =>
      val schema = wider(first :: rest)
      val expected = List(a, b, c)
      val records = expected.map(populate(schema, _))
      val bytes = binaryOf(schema, records*)
      val generic = new GenericDatumReader[GenericData.Record](schema, reader)
      val in = DecoderFactory.get().binaryDecoder(bytes, null)
      val resolved = List.fill(records.size) {
        val record = generic.read(null, in)
        Row(record.get("id").asInstanceOf[Long], record.get("label").toString, record.get("active").asInstanceOf[Boolean])
      }
      val binary = AvroInputStream.binary[Row](using decoder).from(bytes).build(schema, reader)
      val actual = Using.resource(binary)(_.iterator.toList)
      val data = AvroInputStream.data[Row](using decoder).from(container(schema, records)).buildWithReaderSchema(reader)
      val fromFiles = Using.resource(data)(_.iterator.toList)
      DirectStreamReading.prepare(decoder, schema, reader) != null && in.isEnd &&
        resolved == expected && actual == resolved && fromFiles == resolved
    }

  property("reordering retained fields or promoting an int uses Avro resolution") =
    forAll(arbitrary[Int], text, arbitrary[Boolean], arbitrary[Boolean]) { (n, label, active, promote) =>
      val fields = reader.getFields.asScala.map { f =>
        val s = if (promote && f.name == "id") Schema.create(Schema.Type.INT) else f.schema
        new Schema.Field(f.name, s)
      }.toList
      val ordered = if (promote) fields else fields.reverse
      val schema = Schema.createRecord(reader.getName, null, reader.getNamespace, false,
        (new Schema.Field("ignored", string) :: ordered).asJava)
      val id: AnyRef = if (promote) Int.box(n) else Long.box(n.toLong)
      val datum = recordOf(schema, "id" -> id, "label" -> label, "active" -> active, "ignored" -> "unused")
      val stream = AvroInputStream.binary[Row](using decoder).from(binaryOf(schema, datum)).build(schema, reader)
      val actual = Using.resource(stream)(_.iterator.toList)
      DirectStreamReading.prepare(decoder, schema, reader) == null && actual == List(Row(n.toLong, label, active))
    }

  private val leafDecoder = Decoder[Leaves]
  private val leaves = AvroSchema[Leaves]

  property("all primitive leaves agree with the source values across fixed and variable byte widths") =
    forAll(arbitrary[Int], arbitrary[Long], text, Gen.listOf(arbitrary[Byte]), arbitrary[Boolean]) {
      (n, l, label, payload, fixed) =>
        val bytes = (0.toByte :: payload).toArray
        val fields = leaves.getFields.asScala.map { f =>
          val s = if (fixed && (f.name == "bytes" || f.name == "buffer"))
            Schema.createFixed(f.name + "Fixed", null, leaves.getNamespace, bytes.length)
          else f.schema
          new Schema.Field(f.name, s)
        }.toList
        val target = Schema.createRecord(leaves.getName, null, leaves.getNamespace, false, fields.asJava)
        val copied = fields.map(f => new Schema.Field(f.name, f.schema))
        val source = Schema.createRecord(leaves.getName, null, leaves.getNamespace, false,
          (new Schema.Field("drop", string) :: copied).asJava)
        def encoded(name: String, data: Array[Byte]): AnyRef =
          if (fixed) new GenericData.Fixed(source.getField(name).schema, data) else ByteBuffer.wrap(data)
        val f = java.lang.Float.intBitsToFloat(n)
        val d = java.lang.Double.longBitsToDouble(l)
        val datum = recordOf(source, "drop" -> label, "b" -> n, "s" -> ~n, "i" -> n, "l" -> l,
          "f" -> f, "d" -> d, "ok" -> (l < 0), "text" -> label, "bytes" -> encoded("bytes", bytes),
          "buffer" -> encoded("buffer", bytes.reverse))
        val input = AvroInputStream.binary[Leaves](using leafDecoder).from(binaryOf(source, datum)).build(source, target)
        val result = Using.resource(input)(_.iterator.next())
        DirectStreamReading.prepare(leafDecoder, source, target) != null &&
          result.b == n.toByte && result.s == (~n).toShort && result.i == n && result.l == l &&
          java.lang.Float.compare(result.f, f) == 0 && java.lang.Double.compare(result.d, d) == 0 &&
          result.ok == (l < 0) && result.text == label && result.bytes.sameElements(bytes) &&
          result.buffer == ByteBuffer.wrap(bytes.reverse)
    }

  property("a truncated skipped tail never yields a partial row") =
    forAll(row, text, arbitrary[Int]) { (r, suffix, cut) =>
      val schema = wider(List(3 -> 3))
      val tail = (suffix + "!").getBytes(UTF_8)
      val bytes = rawBytes { out =>
        out.writeLong(r.id)
        out.writeString(r.label)
        out.writeBoolean(r.active)
        out.writeBytes(tail)
      }
      val truncated = bytes.dropRight(1 + Math.floorMod(cut, tail.length))
      val stream = AvroInputStream.binary[Row](using decoder).from(truncated).build(schema, reader)
      Using.resource(stream)(s => Try(s.iterator.next()).failed.toOption.exists(_.isInstanceOf[EOFException]))
    }

  case class ValidId(id: Long) { require(id >= 0) }
  private val idReader = Schema.createRecord(reader.getName, null, reader.getNamespace, false,
    java.util.List.of(new Schema.Field("id", long)))
  private val idDecoder = Decoder[ValidId]

  property("constructor failures leave the next row readable after all discarded fields") =
    forAll(row, row, gap) { (bad, good, extra) =>
      val schema = wider(List(extra))
      val first = bad.copy(id = bad.id | Long.MinValue)
      val second = good.copy(id = good.id & Long.MaxValue)
      val bytes = binaryOf(schema, populate(schema, first), populate(schema, second))
      val input = AvroInputStream.binary[ValidId](using idDecoder).from(bytes).build(schema, idReader)
      Using.resource(input) { stream =>
        val it = stream.iterator
        DirectStreamReading.prepare(idDecoder, schema, idReader) != null &&
          Try(it.next()).failed.toOption.exists(_.isInstanceOf[IllegalArgumentException]) &&
          it.next() == ValidId(second.id) && !it.hasNext
      }
    }
}
