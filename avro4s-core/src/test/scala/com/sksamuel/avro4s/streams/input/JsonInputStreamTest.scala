package com.sksamuel.avro4s.streams.input

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroTypeException, LogicalTypes, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, EOFException, IOException}
import java.time.Instant
import java.util.zip.{GZIPInputStream, GZIPOutputStream}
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

  sealed trait State
  case class Failed(reason: String) extends State
  case object Done extends State
  case class Job(id: Int, state: State)

  sealed trait Colour
  case object Red extends Colour
  case class Car(id: Int, colour: Colour)
  case class Truck(id: Int, loads: List[Option[Instant]])
  case class Bill(id: Int, amount: BigDecimal)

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

  test("records that end with a record without values") {
    val schema = AvroSchema[Job]
    val jobs = List(Job(1, Failed("x")), Job(2, Done), Job(3, Done))
    val out = new ByteArrayOutputStream()
    val writer = AvroOutputStream.json[Job].to(out).build()
    jobs.foreach(writer.write)
    writer.close()
    val decoder = Decoder[Job]
    def stream(bytes: Array[Byte]) = AvroInputStream.json[Job](using decoder).from(bytes).build(schema, schema)
    stream(out.toByteArray).iterator.take(10).toList shouldBe jobs
    stream(out.toByteArray).tryIterator.take(10).toList shouldBe jobs.map(Success(_))
    // What such a record holds is still checked.
    val bad = new String(out.toByteArray, "UTF-8").replaceFirst("\\{\\}", "7")
    stream(bad.getBytes("UTF-8")).tryIterator.take(10).map(_.isSuccess).toList shouldBe List(true, false)
  }

  test("a value that cannot be resolved to the reader schema does not end the stream") {
    val reader = AvroSchema[Car]
    val namespace = reader.getNamespace
    val colours = SchemaBuilder.enumeration("Colour").namespace(namespace).symbols("Purple", "Red")
    val writer = SchemaBuilder.record("Car").namespace(namespace).fields().requiredInt("id")
      .name("colour").`type`(colours).noDefault().endRecord()
    val json = List("Red", "Purple", "Red").zipWithIndex.map((colour, id) => s"""{"id":$id,"colour":"$colour"}""").mkString("\n")
    val decoder = Decoder[Car]
    AvroInputStream.json[Car](using decoder).from(json.getBytes("UTF-8")).build(writer, reader).tryIterator.take(10).map(_.toOption).toList shouldBe
      List(Some(Car(0, Red)), None, Some(Car(2, Red)))
  }

  test("schemas with different units are rejected, because Avro would read wrong values") {
    val long = Schema.create(Schema.Type.LONG)
    val micros = LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG))
    val millis = LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG))
    def optional(schema: Schema) = Schema.createUnion(Schema.create(Schema.Type.NULL), schema)
    def truck(time: Schema) = SchemaBuilder.record("Truck").fields().requiredInt("id").name("loads").`type`(Schema.createArray(time)).noDefault().endRecord()
    val decoder = Decoder[Truck]
    def read(writer: Schema, reader: Schema, time: String) =
      AvroInputStream.json[Truck](using decoder).from(s"""{"id":1,"loads":[$time]}""".getBytes("UTF-8")).build(writer, reader).iterator.take(10).toList
    val second = List(Truck(1, List(Some(Instant.ofEpochSecond(1)))))
    intercept[Avro4sConfigurationException](read(truck(micros), truck(millis), "1000000")).getMessage should include("timestamp-micros")
    intercept[Avro4sConfigurationException](read(truck(optional(micros)), truck(optional(millis)), """{"long":1000000}"""))
    read(truck(millis), truck(optional(millis)), "1000") shouldBe second
    read(truck(long), truck(millis), "1000") shouldBe second
    // As the message says, the writer schema is always right.
    read(truck(micros), truck(micros), "1000000") shouldBe second
  }

  test("a decimal as text and a decimal as bytes are rejected, too") {
    def bill(amount: Schema) = SchemaBuilder.record("Bill").fields().requiredInt("id").name("amount").`type`(amount).noDefault().endRecord()
    val text = bill(Schema.create(Schema.Type.STRING))
    val bytes = bill(LogicalTypes.decimal(8, 2).addToSchema(Schema.create(Schema.Type.BYTES)))
    val decoder = Decoder[Bill]
    def read(writer: Schema, reader: Schema) =
      AvroInputStream.json[Bill](using decoder).from("""{"id":1,"amount":"12.34"}""".getBytes("UTF-8")).build(writer, reader).iterator.take(10).toList
    intercept[Avro4sConfigurationException](read(text, bytes))
    intercept[Avro4sConfigurationException](read(bytes, text))
    read(text, text) shouldBe List(Bill(1, BigDecimal("12.34")))
  }

  test("a source that was cut off is an error") {
    val json = List.tabulate(2000)(i => s"""{"text":"line $i"}""").mkString("\n")
    val zipped = new ByteArrayOutputStream()
    val gzip = new GZIPOutputStream(zipped)
    gzip.write(json.getBytes("UTF-8"))
    gzip.close()
    val half = new GZIPInputStream(new ByteArrayInputStream(zipped.toByteArray.take(zipped.size / 2)))
    val results = AvroInputStream.json[Reading](using readingDecoder).from(half).build(readingSchema, readingSchema).tryIterator.take(5000).toList
    results.count(_.isFailure) shouldBe 1
    results.last.failed.get shouldBe an[IOException]
  }

  test("negative zero") {
    val double = Schema.create(Schema.Type.DOUBLE)
    AvroInputStream.json[Double].from("-0.0".getBytes("UTF-8")).build(double, double).iterator.next().equals(-0.0) shouldBe true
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
