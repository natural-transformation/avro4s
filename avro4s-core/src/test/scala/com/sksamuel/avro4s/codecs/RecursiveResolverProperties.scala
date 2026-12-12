package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.generic.{GenericData, GenericRecord}
import org.apache.avro.io.DecoderFactory
import org.scalacheck.Properties
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream
import scala.util.Using

object RecursiveResolverProperties extends Properties("Recursive schema resolution") {
  // A finite chain of nested records exercises genuine schema cycles through
  // both a nullable union and a collection. The final field must be drained.
  private final class Layout(byKey: Boolean) {
    private val child = if (byKey) """{"type":"map","values":"Node"}""" else """{"type":"array","items":"Node"}"""
    private val links = s"""{"name":"links","type":["null",$child],"default":null}"""
    private val value = """{"name":"value","type":"int"}"""
    private val ignored = """{"name":"ignored","type":"string"}"""
    private def schema(fields: String*): Schema = new Schema.Parser().parse(
      s"""{"type":"record","name":"Node","fields":[${fields.mkString(",")}]}""")
    def reader(default: Int) = schema(
      """{"name":"id","aliases":["value"],"type":"long"}""",
      s"""{"name":"extra","type":"int","default":$default}""", links)

    val original = schema(value, links, ignored)
    val reordered = schema(links, value, ignored)
    val first = reader(1)
    val second = reader(2)

    def record(writer: Schema, values: List[Int]): GenericRecord =
      values.foldRight(null: GenericRecord) { (n, next) =>
        val row = new GenericData.Record(writer)
        row.put("value", n)
        row.put("ignored", s"ignored-$n")
        if (next != null) {
          if (byKey) row.put("links", java.util.Map.of("child", next))
          else row.put("links", java.util.List.of(next))
        }
        row
      }

    def matches(row: GenericRecord, values: List[Int], default: Int): Boolean = values match {
      case Nil => row == null
      case n :: rest =>
        val next = row.get("links") match {
          case null => null
          case m: java.util.Map[?, ?] if byKey && m.size() == 1 => m.values().iterator().next()
          case l: java.util.List[?] if !byKey && l.size() == 1 => l.get(0)
        }
        row.get("id").equals(Long.box(n.toLong)) && row.get("extra") == default &&
          matches(next.asInstanceOf[GenericRecord], rest, default)
    }
  }

  private val arrays = new Layout(false)
  private val maps = new Layout(true)

  property("classic reads invalidate both schema inputs and drain trailing writer fields before reuse") =
    forAll { (head: Int, tail: List[Int], keyed: Boolean) =>
      val layout = if (keyed) maps else arrays
      val values = head :: tail.take(10)
      val reversed = values.reverse
      val reader = new ReleasingDatumReader[GenericRecord](layout.original, layout.first,
        new GenericData().setFastReaderEnabled(false))
      def input(writer: Schema) = DecoderFactory.get().binaryDecoder(
        DirectDecodeSupport.binaryOf(writer, layout.record(writer, values), layout.record(writer, reversed)), null)
      def pair(writer: Schema, default: Int): Boolean = {
        val in = input(writer)
        val first = reader.read(null, in)
        layout.matches(first, values, default) && {
          val next = reader.read(first, in)
          (first eq next) && layout.matches(next, reversed, default) && in.isEnd
        }
      }
      val initial = pair(layout.original, 1)
      reader.setExpected(layout.second)
      val changedDefault = pair(layout.original, 2)
      reader.setSchema(layout.reordered)
      val changedOrder = pair(layout.reordered, 2)
      val aware = new DefaultAwareDatumReader[GenericRecord](layout.original, layout.first)
      aware.getData.setFastReaderEnabled(false)
      initial && changedDefault && changedOrder &&
        layout.matches(aware.read(null, input(layout.original)), values, 1)
    }

  private def checkStream(format: AvroFormat, layout: Layout, values: List[Int]): Boolean = {
    val writer = layout.original
    // A fresh identity isolates this trial from any other writer or reader in Avro's cache.
    val reader = layout.reader(1)
    val rows = List(values, ~values.head :: values.reverse)
    val encoder = Encoder.identity[GenericRecord]
    given Decoder[GenericRecord] = new Decoder[GenericRecord] {
      def decode(schema: Schema): Any => GenericRecord = _.asInstanceOf[GenericRecord]
    }
    val (out, in) = format match {
      case AvroFormat.Binary => (AvroOutputStream.binary(writer, encoder), AvroInputStream.binary[GenericRecord])
      case AvroFormat.Json => (AvroOutputStream.json(writer, encoder), AvroInputStream.json[GenericRecord])
      case AvroFormat.Data => (AvroOutputStream.data(writer, encoder), AvroInputStream.data[GenericRecord])
    }
    val sink = new ByteArrayOutputStream()
    Using.resource(out.to(sink).build())(_.write(rows.map(layout.record(writer, _))))
    Using.resource(in.from(sink.toByteArray).build(writer, reader)) { stream =>
      val it = stream.iterator
      rows.forall { expected =>
        layout.matches(it.next(), expected, 1) && !ClassicResolverCache.containsReader(reader)
      } && !it.hasNext
    }
  }

  for (format <- AvroFormat.values; fast <- List(false, true)) {
    property(s"$format resolves aliases, promotion and defaults without caching a recursive reader (fast=$fast)") =
      forAll { (head: Int, tail: List[Int], keyed: Boolean) =>
        val previous = GenericData.get.isFastReaderEnabled
        GenericData.get.setFastReaderEnabled(fast)
        try checkStream(format, if (keyed) maps else arrays, head :: tail.take(8))
        finally GenericData.get.setFastReaderEnabled(previous)
      }
  }
}
