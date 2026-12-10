package com.sksamuel.avro4s.streams.input

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroTypeException, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.EOFException
import scala.util.{Success, Try}

object JsonInputStreamTest {
  case class Reading(text: String = "fallback")
  case class Outer(inner: Reading = Reading())

  val readingSchema: Schema = AvroSchema[Reading]
  // Older versions of the records above, without any values in them.
  val emptySchema: Schema = SchemaBuilder.record("Reading").namespace(readingSchema.getNamespace).fields().endRecord()
  val outerSchema: Schema = AvroSchema[Outer]
  val emptyOuterSchema: Schema = SchemaBuilder.record("Outer").namespace(outerSchema.getNamespace).fields()
    .name("inner").`type`(emptySchema).noDefault().endRecord()

  val readingDecoder: Decoder[Reading] = Decoder[Reading]
  val outerDecoder: Decoder[Outer] = Decoder[Outer]
}

/** Where a JSON stream starts, where it ends, and how it reports malformed JSON. */
class JsonInputStreamTest extends AnyFunSuite with Matchers {
  import JsonInputStreamTest.*

  private def stream(json: String, writer: Schema): AvroInputStream[Reading] =
    AvroInputStream.json[Reading](using readingDecoder).from(json.getBytes("UTF-8")).build(writer, readingSchema)

  // More than any input here holds, so that an endless iterator fails the test instead of hanging it.
  private def read(json: String, writer: Schema): List[Try[Reading]] = stream(json, writer).tryIterator.take(10).toList

  test("a writer record without values gives one value per JSON object") {
    for ((json, count) <- Seq("" -> 0, "  " -> 0, "{}" -> 1, "{}{}" -> 2, "{}\n{ } {}" -> 3))
      withClue(s"'$json': ") {
        read(json, emptySchema) shouldBe List.fill(count)(Success(Reading("fallback")))
        stream(json, emptySchema).iterator.take(10).toList shouldBe List.fill(count)(Reading("fallback"))
      }
  }

  test("a writer record that only holds a record without values") {
    val json = """{"inner":{}} {"inner":{}}"""
    AvroInputStream.json[Outer](using outerDecoder).from(json.getBytes("UTF-8")).build(emptyOuterSchema, outerSchema)
      .iterator.take(10).toList shouldBe List(Outer(), Outer())
  }

  test("a record without values must still be what the writer schema says") {
    def read(json: String) =
      AvroInputStream.json[Outer](using outerDecoder).from(json.getBytes("UTF-8")).build(emptyOuterSchema, outerSchema)
        .tryIterator.take(10).toList
    for (bad <- Seq("{}", """{"inner":7}""", """{"inner":null}""", """{"inner":[]}""", """{"other":{}}"""))
      withClue(s"'$bad': ") {
        val results = read(bad)
        results.map(_.isSuccess) shouldBe List(false)
        results.head.failed.get shouldBe an[AvroTypeException]
        // The bad record ends the stream, and the good one before it is kept.
        read("""{"inner":{}}""" + bad + """{"inner":{}}""").map(_.isSuccess) shouldBe List(true, false)
      }
  }

  test("a writer record whose fields the reader does not have") {
    val writer = SchemaBuilder.record("Reading").namespace(readingSchema.getNamespace).fields().requiredInt("old").endRecord()
    read("""{"old":1}{"old":2}""", writer) shouldBe List.fill(2)(Success(Reading("fallback")))
  }

  test("input that is not a JSON object, for a writer record without values, is one failure") {
    for (json <- Seq("{", "[1]", "1 {}", "?")) withClue(s"'$json': ") {
      val results = read(json, emptySchema)
      results should have size 1
      results.head.isFailure shouldBe true
    }
    read("{} ?", emptySchema).map(_.isSuccess) shouldBe List(true, false)
    intercept[AvroTypeException](stream("[1]", emptySchema).iterator.next())
  }

  test("one value from a stream of records without values") {
    def single(json: String) =
      AvroJsonInputStream[Reading](new java.io.ByteArrayInputStream(json.getBytes("UTF-8")), emptySchema, readingSchema)(using readingDecoder).singleEntity
    single("{}") shouldBe Success(Reading("fallback"))
    single("").failed.get shouldBe an[EOFException]
  }

  test("every complete value is returned before malformed input is reported") {
    def read[T: Decoder](json: String, schema: Schema): List[Option[T]] =
      AvroInputStream.json[T].from(json.getBytes("UTF-8")).build(schema, schema).tryIterator.take(10).map(_.toOption).toList
    val int = SchemaBuilder.builder.intType
    val string = SchemaBuilder.builder.stringType
    val double = SchemaBuilder.builder.doubleType
    val optional = SchemaBuilder.unionOf.nullType.and.intType.endUnion
    read[Int]("1 2 ?", int) shouldBe List(Some(1), Some(2), None)
    read[Int]("1 2", int) shouldBe List(Some(1), Some(2))
    read[Int]("1 \"x\" 2", int) shouldBe List(Some(1), None)
    read[String](""""a" "é\u00e9" ?""", string) shouldBe List(Some("a"), Some("éé"), None)
    read[Double]("1.5 1.7976931348623157E308 0.1 ?", double) shouldBe List(Some(1.5), Some(Double.MaxValue), Some(0.1), None)
    read[List[Int]]("[1,2] [] [3,", SchemaBuilder.array.items(int)) shouldBe List(Some(List(1, 2)), Some(Nil), None)
    read[Map[String, Int]]("""{"a":1} {} ?""", SchemaBuilder.map.values(int)) shouldBe List(Some(Map("a" -> 1)), Some(Map.empty), None)
    read[Option[Int]]("""{"int":1} null ?""", optional) shouldBe List(Some(Some(1)), Some(None), None)
    read[Reading]("""{"text":"a"} {"text":"b"} ?""", readingSchema)(using readingDecoder) shouldBe List(Some(Reading("a")), Some(Reading("b")), None)
  }

  test("a malformed first token is reported by the read, as a later one is") {
    val good = """{"text":"a"}"""
    for (bad <- Seq("?", "{\"text\":", "}")) withClue(s"'$bad': ") {
      val first = stream(bad, readingSchema)
      val results = first.tryIterator.take(10).toList
      results should have size 1
      // Reading again does not start in the middle of the malformed input.
      first.tryIterator.take(10).toList.filter(_.isSuccess) shouldBe Nil
      read(good + bad, readingSchema).map(_.isSuccess) shouldBe List(true, false)
      val thrown = stream(bad, readingSchema)
      intercept[Exception](thrown.iterator.next()).getClass shouldBe results.head.failed.get.getClass
    }
  }
}
