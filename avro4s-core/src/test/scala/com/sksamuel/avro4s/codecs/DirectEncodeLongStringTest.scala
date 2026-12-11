package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroSchema, Encoder}
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite

object DirectEncodeLongStringTest {

  final case class Page(id: Int, title: String, body: String, notes: List[String], end: Long)
  val pageSchema: Schema = AvroSchema[Page]
  val pageEncoder: Encoder[Page] = Encoder[Page]

  final case class Draft(body: String, revision: Option[Int])
  val draftEncoder: Encoder[Draft] = Encoder[Draft]
  // Avro's generic writer finds no branch for an Int in this union.
  val draftSchema: Schema = SchemaBuilder.record("Draft").fields()
    .requiredString("body")
    .name("revision").`type`(SchemaBuilder.unionOf.nullType.and.longType.endUnion).noDefault()
    .endRecord()
}

/**
  * The scratch encoder of a stream keeps the first long string of a record outside its array.
  * The bytes of the record must still come out in order, for every mix of long and short
  * strings, and on both ways out: a stream and a byte array.
  */
class DirectEncodeLongStringTest extends AnyFunSuite with StreamParity {

  import DirectEncodeLongStringTest.*

  // Around the sizes where strings and records are treated differently: 24, 512 and 2048 chars.
  private val lengths = Seq(0, 1, 23, 24, 25, 63, 64, 65, 126, 127, 128, 129, 511, 512, 513, 1024, 2030, 2047, 2048, 2049, 5000)
  private val texts = for (length <- lengths; end <- Seq("", "é", "日")) yield "x" * length + end

  test("a string on its own") {
    streamsLikeGenericPath(Encoder[String], SchemaBuilder.builder.stringType)(texts*)
  }

  test("a long string first, in the middle and last, with other values around it") {
    val pages = texts.map(text => Page(1, "t", text, List("a", "b"), 5L)) ++
      texts.map(text => Page(2, text, "b", Nil, -5L)) ++
      texts.map(text => Page(3, "", "", List("a", text), 0L))
    streamsLikeGenericPath(pageEncoder, pageSchema)(pages*)
  }

  test("several long strings in one record") {
    val long = texts.filter(_.length > 120)
    val pages = for (a <- long; b <- long) yield Page(1, a, b, List("short", a, "é", b), 7L)
    streamsLikeGenericPath(pageEncoder, pageSchema)(pages*)
  }

  test("short records after a long one") {
    val long = Page(1, "t", "x" * 5000, Nil, 1L)
    val short = Page(2, "t", "x", Nil, 1L)
    streamsLikeGenericPath(pageEncoder, pageSchema)(short, long, short, short, long)
  }

  test("a failure after a long string leaves what the generic path leaves") {
    val long = "x" * 5000
    streamsLikeGenericPath(draftEncoder, draftSchema)(Draft(long, None), Draft(long, Some(1)), Draft("a", None))
  }

  test("long map keys and Java strings") {
    streamsLikeGenericPath(Encoder[Map[String, String]], SchemaBuilder.map.values.stringType)(texts.map(text => Map(text -> "v", "k" -> text))*)
    streamsLikeGenericPath(Encoder[List[String]], Schema.createArray(DirectEncodeNullValueTest.javaStringSchema))(texts.toList, texts.reverse.toList)
  }
}
