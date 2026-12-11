package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericDatumWriter, GenericRecord}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

object DirectDecodeEvolutionTest {
  case class Point(x: Int, y: Int)
  case class Four(a: Int, @AvroAlias("oldB") b: String = "none", c: Option[Long], d: Point = Point(8, 9))

  val ids = new AtomicInteger
  case class Counted(name: String, id: Int = DirectDecodeEvolutionTest.ids.incrementAndGet())
  case class FailingDefault(name: String, id: Int = sys.error("the default failed"))
  case class Pair(@AvroAlias("old") first: Option[String], @AvroAlias("old") second: Option[String])
  case class Transients(a: Int, @AvroTransient skipped: Option[Int], b: String = "b", @AvroTransient(true) kept: Int = 5, c: Int)
  case class Times(at: Instant, all: List[Instant])
  case class Options(all: List[Option[String]], named: Map[String, Option[Int]], time: Option[Instant])
  case class Line(from: Point, to: Option[Point])
  // Both have a number of their own, from the same counter.
  case class Article(name: String, id: Int = DirectDecodeEvolutionTest.ids.incrementAndGet())
  case class Order(id: Int = DirectDecodeEvolutionTest.ids.incrementAndGet(), articles: List[Article])
  case class Checked(a: Code, b: Code, c: Code)
  case class Code(value: Int)
  case class Lines(name: String, lines: List[Line] = Nil, best: Line = Line(Point(0, 0), None))

  val fourDecoder: Decoder[Four] = Decoder[Four]
}

/**
  * Schemas that are not the one of the class: fields that are missing, renamed, in another order, or optional
  * when the class says required. Reading directly has to give what the generic path gives, errors too.
  */
class DirectDecodeEvolutionTest extends AnyFunSuite with Matchers {
  import DirectDecodeEvolutionTest.*
  import DirectDecodeSupport.*

  private val int = Schema.create(Schema.Type.INT)
  private val long = Schema.create(Schema.Type.LONG)
  private val string = Schema.create(Schema.Type.STRING)
  private val nullSchema = Schema.create(Schema.Type.NULL)
  private def nullable(schema: Schema) = Schema.createUnion(nullSchema, schema)

  private def schemaOf(name: String, fields: (String, Schema)*): Schema =
    fields.foldLeft(SchemaBuilder.record(name).fields()) { case (builder, (field, schema)) =>
      builder.name(field).`type`(schema).noDefault()
    }.endRecord()

  private val point = schemaOf("Point", "x" -> int, "y" -> int)
  // It lacks a required field.
  private val halfPoint = schemaOf("Point", "x" -> int)

  /** Both paths give `expected`, and leave nothing behind. */
  private def check[T](decoder: Decoder[T], schema: Schema, record: GenericRecord)(expected: Any): Unit = {
    val (generic, direct) = bothOutcomes(decoder, schema, binaryOf(schema, record))
    direct shouldBe generic
    generic shouldBe (Right(normalize(expected)), 0)
  }

  /** Both paths fail with this message, after the whole record. */
  private def checkFailure[T](decoder: Decoder[T], schema: Schema, record: GenericRecord)(message: String): Unit = {
    val (generic, direct) = bothOutcomes(decoder, schema, binaryOf(schema, record))
    direct shouldBe generic
    generic match {
      case (Left((_, text: String)), 0) => text should include(message)
      case other => fail(s"$other")
    }
  }

  private def readerName[T](decoder: Decoder[T], schema: Schema): String = decoder.directReader(schema).getClass.getSimpleName

  // ---- every combination ----

  // What a schema can have for each field of Four: nothing, or fields with a value for them.
  private val choices: Seq[Seq[Seq[(String, Schema, Seq[Any])]]] = {
    def record(schema: Schema, values: Any*) =
      recordOf(schema, (0 until values.size).map(i => schema.getFields.get(i).name -> values(i))*)
    Seq(
      Seq(Nil, Seq(("a", int, Seq(1, 2))), Seq(("a", nullable(int), Seq(null, 2)))),
      Seq(Nil, Seq(("b", string, Seq("x", "y"))), Seq(("oldB", string, Seq("x", "y"))), Seq(("b", string, Seq("x", "y")), ("oldB", string, Seq("v", "w"))),
        Seq(("b", int, Seq(1, 2)))),
      Seq(Nil, Seq(("c", long, Seq(1L, 2L))), Seq(("c", nullable(long), Seq(null, 2L))), Seq(("c", nullSchema, Seq(null, null))), Seq(("c", string, Seq("x", "y")))),
      Seq(Nil, Seq(("d", point, Seq(record(point, 1, 2), record(point, 3, 4)))), Seq(("d", halfPoint, Seq(record(halfPoint, 1), record(halfPoint, 3))))),
      Seq(Nil, Seq(("extra", Schema.createArray(string), Seq(java.util.List.of("x"), java.util.List.of())))))
  }

  private val combinations: Seq[Seq[(String, Schema, Seq[Any])]] =
    for (a <- choices(0); b <- choices(1); c <- choices(2); d <- choices(3); extra <- choices(4)) yield a ++ b ++ c ++ d ++ extra

  // Each schema in three orders of its fields, with the two records of it.
  private val cases: Seq[(Schema, Seq[GenericRecord])] =
    for (fields <- combinations; order <- Seq(fields, fields.reverse, fields.drop(2) ++ fields.take(2))) yield {
      val schema = schemaOf("Four", order.map((name, schema, _) => name -> schema)*)
      schema -> Seq(0, 1).map(i => recordOf(schema, order.map((name, _, values) => name -> values(i))*))
    }

  test("every combination of fields, in three orders") {
    val decoder = fourDecoder
    val outcomes = for ((schema, records) <- cases; record <- records) yield withClue(s"$schema, $record: ") {
      val (generic, direct) = bothOutcomes(decoder, schema, binaryOf(schema, record))
      direct shouldBe generic
      generic
    }
    // Not all of them fail, and not all of them succeed.
    cases.size shouldBe 3 * 3 * 5 * 5 * 3 * 2
    outcomes.count { case (Right(_), 0) => true; case _ => false } should be > 500
    outcomes.count { case (Left(_), _) => true; case _ => false } should be > 500
  }

  test("every combination of fields, in a data file without a reader schema") {
    given decoder: Decoder[Four] = fourDecoder
    for ((schema, records) <- cases) withClue(s"$schema: ") {
      val out = new ByteArrayOutputStream()
      val writer = new DataFileWriter[GenericRecord](new GenericDatumWriter[GenericRecord](schema)).create(schema, out)
      (records ++ records).foreach(writer.append)
      writer.close()
      val expected = (records ++ records).map(record => bothOutcomes(decoder, schema, binaryOf(schema, record))._1.asInstanceOf[(Any, Int)]._1)
      val stream = AvroInputStream.data[Four].from(out.toByteArray).build
      stream.tryIterator.take(10).map(value => outcome(normalize(value.get))).toList shouldBe expected
    }
  }

  test("a record with missing, renamed or extra fields is read directly") {
    for (schema <- Seq(schemaOf("Four", "a" -> int), schemaOf("Four", "extra" -> int, "a" -> int, "oldB" -> string), schemaOf("Four", "a" -> nullable(int), "c" -> long)))
      withClue(s"$schema: ")(readerName(Decoder[Four], schema) should endWith("RecordReader"))
    // With the fields in another order, decoders and defaults would run in another order too.
    readerName(Decoder[Four], schemaOf("Four", "oldB" -> string, "a" -> int)) shouldBe "FallbackReader"
    // The optional field is written as a required one.
    readerName(Decoder[Option[String]], string) shouldBe "MappedReader"
    // Two parameters cannot both consume one field.
    readerName(Decoder[Pair], schemaOf("Pair", "old" -> string)) shouldBe "FallbackReader"
  }

  // ---- fields that are missing ----

  test("a missing field takes its default, or is None, or is an error that names it") {
    val schema = schemaOf("Four", "a" -> int)
    check(Decoder[Four], schema, recordOf(schema, "a" -> 1))(Four(1, "none", None, Point(8, 9)))
    val other = schemaOf("Four", "b" -> string)
    checkFailure(Decoder[Four], other, recordOf(other, "b" -> "x"))("\"a\"")
  }

  test("a missing required field of a nested record does not become the default around it") {
    val schema = schemaOf("Four", "a" -> int, "d" -> halfPoint)
    checkFailure(Decoder[Four], schema, recordOf(schema, "a" -> 1, "d" -> recordOf(halfPoint, "x" -> 1)))("\"y\"")
    // Deeper, in a list and in an option, with defaults all around.
    val line = schemaOf("Line", "from" -> point, "to" -> nullable(halfPoint))
    val lines = schemaOf("Lines", "name" -> string, "lines" -> Schema.createArray(line))
    def lineTo(to: GenericRecord) = recordOf(line, "from" -> recordOf(point, "x" -> 1, "y" -> 2), "to" -> to)
    checkFailure(Decoder[Lines], lines, recordOf(lines, "name" -> "l", "lines" -> java.util.List.of(lineTo(recordOf(halfPoint, "x" -> 1)))))("\"y\"")
    check(Decoder[Lines], lines, recordOf(lines, "name" -> "l", "lines" -> java.util.List.of(lineTo(null))))(
      Lines("l", List(Line(Point(1, 2), None))))
  }

  test("a default runs once for each record that needs it, and never for another") {
    val without = schemaOf("Counted", "name" -> string)
    val withId = schemaOf("Counted", "name" -> string, "id" -> int)
    val badId = schemaOf("Counted", "name" -> string, "id" -> string)
    for (path <- Seq[(Decoder[Counted], Schema, Array[Byte]) => Counted](generic, direct)) {
      def read(schema: Schema, values: (String, Any)*) = path(Decoder[Counted], schema, binaryOf(schema, recordOf(schema, values*)))
      val before = ids.get
      List.fill(3)(read(without, "name" -> "a").id) shouldBe List(before + 1, before + 2, before + 3)
      read(withId, "name" -> "a", "id" -> 77).id shouldBe 77
      read(badId, "name" -> "a", "id" -> "x").id shouldBe before + 4
      ids.get shouldBe before + 4
    }
    // One reader for several records too.
    val reader = Decoder[Counted].directReader(without)
    val before = ids.get
    val in = org.apache.avro.io.DecoderFactory.get().binaryDecoder(binaryOf(without, Seq.fill(3)(recordOf(without, "name" -> "a"))*), null)
    List.fill(3)(reader.read(in).id) shouldBe List(before + 1, before + 2, before + 3)
  }

  test("a default that replaces values that cannot be read runs for each of them") {
    val badId = schemaOf("Counted", "name" -> string, "id" -> string)
    val bytes = binaryOf(badId, Seq.fill(3)(recordOf(badId, "name" -> "a", "id" -> "x"))*)
    val in = org.apache.avro.io.DecoderFactory.get().binaryDecoder(bytes, null)
    val reader = Decoder[Counted].directReader(badId)
    val before = ids.get
    List.fill(3)(reader.read(in).id) shouldBe List(before + 1, before + 2, before + 3)
  }

  test("a schema with other fields than the class has, or in another order: defaults run in the order of the class") {
    val article = schemaOf("Article", "name" -> string)
    val articles = Schema.createArray(article)
    val text = java.util.List.of(recordOf(article, "name" -> "x"), recordOf(article, "name" -> "y"))
    for (fields <- Seq(Seq("articles" -> articles), Seq("old" -> string, "articles" -> articles), Seq("articles" -> articles, "old" -> string))) withClue(s"${fields.map(_._1)}: ") {
      val schema = schemaOf("Order", fields*)
      val record = recordOf(schema, fields.map((name, _) => name -> (if (name == "old") "z" else text))*)
      for (path <- Seq[(Decoder[Order], Schema, Array[Byte]) => Order](generic, direct)) {
        val before = ids.get
        path(Decoder[Order], schema, binaryOf(schema, record)) shouldBe Order(before + 1, List(Article("x", before + 2), Article("y", before + 3)))
      }
    }
  }

  test("a schema with the fields in another order: decoders run in the order of the class") {
    val decoded = scala.collection.mutable.ListBuffer.empty[Int]
    given Decoder[Code] = Decoder[Int].map { value => decoded += value; Code(value) }
    val schema = schemaOf("Checked", "c" -> int, "a" -> int, "b" -> int)
    val bytes = binaryOf(schema, recordOf(schema, "a" -> 1, "b" -> 2, "c" -> 3))
    for (read <- Seq[(Decoder[Checked], Schema, Array[Byte]) => Checked](generic, direct)) {
      decoded.clear()
      read(Decoder[Checked], schema, bytes) shouldBe Checked(Code(1), Code(2), Code(3))
      decoded.toList shouldBe List(1, 2, 3)
    }
  }

  test("a schema with more fields than the class has: nothing is decoded after the first failure") {
    val decoded = scala.collection.mutable.ListBuffer.empty[Int]
    given Decoder[Code] = Decoder[Int].map { value =>
      decoded += value
      if (value < 0) throw new IllegalArgumentException(s"bad $value")
      Code(value)
    }
    val schema = schemaOf("Checked", "x" -> string, "a" -> int, "y" -> Schema.createArray(int), "b" -> int, "c" -> int, "z" -> string)
    def record(a: Int, b: Int, c: Int) = recordOf(schema, "x" -> "x", "a" -> a, "y" -> java.util.List.of(1), "b" -> b, "c" -> c, "z" -> "z")
    def log(read: => Any): (Any, List[Int]) = { decoded.clear(); (read, decoded.toList) }
    for ((a, b, c) <- Seq((1, 2, 3), (-1, 2, 3), (1, -2, 3), (1, 2, -3), (-1, -2, -3))) withClue(s"$a, $b, $c: ") {
      val bytes = binaryOf(schema, record(a, b, c))
      val decoder = Decoder[Checked]
      log(outcome(direct(decoder, schema, bytes))) shouldBe log(outcome(generic(decoder, schema, bytes)))
    }
    // The record after one that fails is read from its start.
    val (genericValues, directValues) = bothStreams(Decoder[Checked], schema, binaryOf(schema, record(1, -2, 3), record(4, 5, 6)))
    directValues shouldBe genericValues
    directValues.last shouldBe Right(normalize(Checked(Code(4), Code(5), Code(6))))
  }

  test("a default that fails") {
    val without = schemaOf("FailingDefault", "name" -> string)
    val withId = schemaOf("FailingDefault", "name" -> string, "id" -> int)
    val idFirst = schemaOf("FailingDefault", "id" -> string, "name" -> string)
    checkFailure(Decoder[FailingDefault], without, recordOf(without, "name" -> "a"))("the default failed")
    check(Decoder[FailingDefault], withId, recordOf(withId, "name" -> "a", "id" -> 5))(FailingDefault("a", 5))
    checkFailure(Decoder[FailingDefault], idFirst, recordOf(idFirst, "id" -> "x", "name" -> "a"))("the default failed")
  }

  test("missing fields next to transient ones") {
    for (fields <- Seq(Seq("a" -> int, "c" -> int), Seq("c" -> int, "a" -> int), Seq("a" -> int, "b" -> string, "c" -> int), Seq("a" -> int, "kept" -> int, "c" -> int))) {
      val schema = schemaOf("Transients", fields*)
      val record = recordOf(schema, fields.map((name, schema) => name -> (if (schema == int) 3 else "x"))*)
      val b = if (fields.exists(_._1 == "b")) "x" else "b"
      check(Decoder[Transients], schema, record)(Transients(3, None, b, 5, 3))
    }
  }

  test("two fields with the same alias") {
    val schema = schemaOf("Pair", "old" -> string)
    check(Decoder[Pair], schema, recordOf(schema, "old" -> "x"))(Pair(Some("x"), Some("x")))
  }

  // ---- values that are optional in one, and required in the other ----

  private val millis = org.apache.avro.LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG))

  test("values that the class requires, and that can be null in the data") {
    val schema = schemaOf("Times", "at" -> nullable(millis), "all" -> Schema.createArray(nullable(millis)))
    val one = Instant.ofEpochMilli(1)
    check(Decoder[Times], schema, recordOf(schema, "at" -> 1L, "all" -> java.util.List.of(1L)))(Times(one, List(one)))
    for (record <- Seq(recordOf(schema, "at" -> null, "all" -> java.util.List.of()), recordOf(schema, "at" -> 1L, "all" -> java.util.Arrays.asList(1L, null)))) {
      val (generic, direct) = bothOutcomes(Decoder[Times], schema, binaryOf(schema, record))
      direct shouldBe generic
    }
  }

  test("a field that cannot be read with its schema, nor without null, fails with the first error") {
    val schema = schemaOf("Times", "at" -> nullable(string), "all" -> Schema.createArray(millis))
    outcome(Decoder[Times].directReader(schema)) shouldBe outcome(Decoder[Times].decode(schema))
    outcome(Decoder[Times].directReader(schema)).isLeft shouldBe true
  }

  test("a required value that a function turns into null is Some(null)") {
    val decoder: Decoder[Option[String]] = {
      given Decoder[String] = Decoder.given_Decoder_String.map(text => if (text.isEmpty) null else text)
      Decoder[Option[String]]
    }
    val (generic, direct) = bothOutcomes(decoder, string, binaryOf(string, ""))
    direct shouldBe generic
    generic shouldBe (Right(normalize(Some(null))), 0)
  }

  test("values that are optional in the class, and required in the data") {
    val schema = schemaOf("Options", "all" -> Schema.createArray(string), "named" -> Schema.createMap(int), "time" -> millis)
    val record = recordOf(schema, "all" -> java.util.List.of("x", "y"), "named" -> java.util.Map.of("a", 1), "time" -> 1L)
    check(Decoder[Options], schema, record)(Options(List(Some("x"), Some("y")), Map("a" -> Some(1)), Some(Instant.ofEpochMilli(1))))
  }
}
