package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.file.DataFileStream
import org.apache.avro.generic.{GenericData, GenericDatumReader, GenericRecord}

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets.UTF_8
import scala.jdk.CollectionConverters.*

/** The files in src/test/resources/enums. The README there says what they are and who wrote them. */
object EnumFixtures {

  val variants: Seq[String] = Seq("derived", "reordered", "renamed", "grown", "mixed", "shrunk")
  val external: Seq[String] = variants.map(name => s"external/$name")
  // shrunk has fewer symbols than there are cases, so released versions cannot write it.
  val released: Seq[String] = variants.init.map(name => s"released/$name")

  def bytes(path: String): Array[Byte] = {
    val in = getClass.getResourceAsStream(s"/enums/$path")
    require(in != null, s"There is no file enums/$path")
    try in.readAllBytes() finally in.close()
  }

  def schemaOf(variant: String): Schema = new Schema.Parser().parse(new String(bytes(s"schemas/$variant.avsc"), UTF_8))

  /** The symbols that are in each data file, as another implementation of Avro reads them. */
  val stored: Map[String, Seq[String]] = lines("stored.txt")

  /** What avro4s 5.3.0 reads in each data file. A record that it cannot read is the line "error". */
  val readByReleased: Map[String, Seq[String]] = lines("read-by-released.txt")

  /** The lines about each file, in the order of its records. */
  private def lines(path: String): Map[String, Seq[String]] =
    new String(bytes(path), UTF_8).linesIterator.toSeq
      .map { line => val Array(file, reading) = line.split(": ", 2): @unchecked; file -> reading }
      .groupMap(_._1)(_._2)

  /** The records of a data file as Avro's own reader gives them: avro4s has no part in it. */
  def plainRecords(file: Array[Byte]): (Schema, Seq[GenericRecord]) = {
    val stream = new DataFileStream[GenericRecord](new ByteArrayInputStream(file), new GenericDatumReader[GenericRecord]())
    try (stream.getSchema, stream.iterator.asScala.toList) finally stream.close()
  }

  /** A record as a line of stored.txt. */
  def line(record: GenericRecord): String = {
    val sizes = record.get("sizes").asInstanceOf[java.util.List[?]].asScala.mkString(",")
    val colours = record.get("colours").asInstanceOf[java.util.Map[?, ?]].asScala.toSeq.map((key, value) => s"$key=$value").sorted
    s"${record.get("id")} ${record.get("size")} ${record.get("colour")} ${record.get("heat")} " +
      s"${Option(record.get("spare")).getOrElse("none")} $sizes ${colours.mkString(",")}"
  }

  /** The codecs for shirts that the standard derivation gives, as in all versions 5.x. */
  object Derived {
    val encoder: Encoder[Shirt] = Encoder[Shirt]
    val decoder: Decoder[Shirt] = Decoder[Shirt]
  }

  object ByName {
    given Codec[Size] = EnumCodec(EnumMapping.ByName)
    given Codec[Colour] = EnumCodec(EnumMapping.ByName)
    given Codec[Heat] = EnumCodec(EnumMapping.ByName)
    val encoder: Encoder[Shirt] = Encoder[Shirt]
    val decoder: Decoder[Shirt] = Decoder[Shirt]
  }

  object LegacyPositional {
    given Codec[Size] = EnumCodec(EnumMapping.LegacyPositional)
    given Codec[Colour] = EnumCodec(EnumMapping.LegacyPositional)
    given Codec[Heat] = EnumCodec(EnumMapping.LegacyPositional)
    val encoder: Encoder[Shirt] = Encoder[Shirt]
    val decoder: Decoder[Shirt] = Decoder[Shirt]
  }
}
