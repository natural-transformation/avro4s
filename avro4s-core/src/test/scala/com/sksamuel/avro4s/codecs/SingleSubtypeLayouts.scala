package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.SingleSubtypeModel.*
import org.apache.avro.Schema
import org.apache.avro.file.DataFileStream
import org.apache.avro.generic.{GenericData, GenericDatumReader}

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The fixtures in `src/test/resources/single-subtype`, and the codecs to read and write them with. */
object SingleSubtypeLayouts {

  /** The schema and the codecs of one type, derived in one scope. */
  final case class Typed[T](schema: Schema, encoder: Encoder[T], decoder: Decoder[T])

  object Typed {
    def of[T](using schemaFor: SchemaFor[T], encoder: Encoder[T], decoder: Decoder[T]): Typed[T] =
      Typed(AvroSchema[T], encoder, decoder)
  }

  final case class Defaulted(event: Event = Created("default", 0L), tail: Int)

  /** Derives every enclosing codec from the given codecs of Event. A given outside this class would not count. */
  final class Layout(using SchemaFor[Event], Encoder[Event], Decoder[Event]) {
    val event: Typed[Event] = Typed.of
    val list: Typed[List[Event]] = Typed.of
    val map: Typed[Map[String, Event]] = Typed.of
    val envelope: Typed[Envelope] = Typed.of
    val batch: Typed[Batch] = Typed.of
    val defaulted: Typed[Defaulted] = Typed.of
    val option: Typed[Option[Event]] = Typed.of
    val right: Typed[Either[String, Event]] = Typed.of
    val left: Typed[Either[Event, String]] = Typed.of
  }

  /** The derived codecs, without any choice of a layout. */
  val default: Layout = new Layout(using SchemaFor.derived, Encoder.derived, Decoder.derived)

  /** The derived codecs with only the schema supplied. */
  val supplied: Layout = { import UnionEvent.given; new Layout }

  /** The workaround of the migration guide for 5.2.0 to 5.5.0. */
  val workaround: Layout = { import PinnedEvent.given; new Layout }

  /** The layouts that put Event in a one-branch union, as 5.1.0 did. */
  val unions: List[(String, Layout)] = List("the supplied schema" -> supplied, "the workaround" -> workaround)

  val layouts: List[(String, Layout)] = ("the derived layout" -> default) :: unions

  final case class Fixture[T](name: String, values: List[T])(val codecs: Layout => Typed[T])

  val fixtures: List[Fixture[?]] = List(
    Fixture("event", events)(_.event),
    Fixture("list", List(events))(_.list),
    Fixture("map", List(Map("k" -> first)))(_.map),
    Fixture("envelope", envelopes)(_.envelope),
    Fixture("batch", List(batch))(_.batch))

  /** The version that wrote a one-branch union, and the one that writes the bare record. */
  val Union = "5.1.0"
  val Bare = "5.5.0"

  def bytes(file: String): Array[Byte] =
    Using.resource(getClass.getResourceAsStream(s"/single-subtype/$file"))(_.readAllBytes())

  def text(file: String): String = new String(bytes(file), "UTF-8")

  def schemaOf(version: String, name: String): Schema = new Schema.Parser().parse(text(s"$version/$name.avsc"))

  /** The header and the records of a data file, read by Avro alone. */
  def plain(file: Array[Byte]): (Schema, List[String]) =
    Using.resource(new DataFileStream[Any](new ByteArrayInputStream(file), new GenericDatumReader[Any]())) { stream =>
      (stream.getSchema, stream.iterator.asScala.map(GenericData.get.toString(_)).toList)
    }

  def write[T](format: AvroFormat, codecs: Typed[T], schema: Schema, values: List[T]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val builder = format match {
      case AvroFormat.Binary => AvroOutputStream.binary[T](schema, codecs.encoder)
      case AvroFormat.Json => AvroOutputStream.json[T](schema, codecs.encoder)
      case AvroFormat.Data => AvroOutputStream.data[T](schema, codecs.encoder)
    }
    Using.resource(builder.to(out).build())(stream => values.foreach(stream.write(_)))
    out.toByteArray
  }

  /** At most `limit` values: a bare empty record has no bytes, so a wrong schema can yield it for ever. */
  def read[T](stream: AvroInputStream[T], limit: Int = 10): List[T] =
    Using.resource(stream)(_.iterator.take(limit).toList)

  def source[T](format: AvroFormat, decoder: Decoder[T], bytes: Array[Byte]): AvroInputStreamBuilderWithSource[T] =
    (format match {
      case AvroFormat.Binary => AvroInputStream.binary[T](using decoder)
      case AvroFormat.Json => AvroInputStream.json[T](using decoder)
      case AvroFormat.Data => AvroInputStream.data[T](using decoder)
    }).from(bytes)

  def hex(bytes: Array[Byte]): String = bytes.map(b => f"$b%02x").mkString(" ")
}
