package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.apache.avro.io.EncoderFactory
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.util.UUID
import scala.jdk.CollectionConverters.*

object DirectDecodeFailureTest {
  case class Ids(first: UUID, list: List[UUID], map: Map[String, UUID], option: Option[UUID], n: Int)
  case class Positive(n: Int) {
    require(n > 0, s"not positive: $n")
  }
  case class HasPositive(p: Positive, after: String)
  case class TwoBad(a: UUID, b: UUID)
  case class Defaults(a: UUID = new UUID(0L, 1L), b: Int, c: UUID = new UUID(0L, 2L))
  case class Strict(@AvroTransient(useDefault = true) missing: Int, n: Int)
  case class Reordered(a: UUID = new UUID(0L, 3L), b: String, c: UUID)
}

/**
  * Failure behaviour of the direct path against the generic path, on the same bytes.
  * A conversion failure fails only its record: the stream continues at the next record.
  * The generic path is forced by a writer schema that differs only in a property.
  */
class DirectDecodeFailureTest extends AnyFunSuite with Matchers {
  import DirectDecodeFailureTest.*
  import DirectDecodeSupport.outcome

  private def notEqual(schema: Schema): Schema = {
    val copy = new Schema.Parser().parse(schema.toString)
    copy.addProp("direct-decode-test", "generic")
    copy
  }

  private def binary(schema: Schema, records: Seq[GenericData.Record]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val enc = EncoderFactory.get().binaryEncoder(out, null)
    val writer = new GenericDatumWriter[Any](schema)
    records.foreach(writer.write(_, enc))
    enc.flush()
    out.toByteArray
  }

  private def record(schema: Schema, values: (String, Any)*): GenericData.Record = {
    val r = new GenericData.Record(schema)
    values.foreach((k, v) => r.put(k, v))
    r
  }

  /** Every outcome of iterator.next() until the end, at most 10. */
  private def drain[T](iterator: Iterator[T]): List[Any] =
    Iterator.continually(iterator).takeWhile(_.hasNext).take(10).map(it => outcome(it.next())).toList

  /** Iterator and tryIterator outcomes of a binary stream with this writer schema. */
  private def readAll[T: Decoder](bytes: Array[Byte], writer: Schema, reader: Schema): (List[Any], List[Any]) = {
    val it = drain(AvroInputStream.binary[T].from(bytes).build(writer, reader).iterator)
    val tried = AvroInputStream.binary[T].from(bytes).build(writer, reader).tryIterator.toList
      .map(_.toEither.left.map(e => (e.getClass, e.getMessage)))
    (it, tried)
  }

  private val good = "123e4567-e89b-12d3-a456-426614174000"

  test("a bad value inside a list, a map or an option fails its record only") {
    val schema = AvroSchema[Ids]
    def ids(first: String, list: Seq[String], map: Map[String, String], option: String, n: Int) = record(schema,
      "first" -> first, "list" -> list.asJava, "map" -> map.asJava, "option" -> option, "n" -> n)
    val bytes = binary(schema, Seq(
      ids(good, Seq(good, "bad-1", good, "bad-2"), Map.empty, null, 1),
      ids(good, Nil, Map("a" -> good, "b" -> "bad-b", "c" -> "bad-c"), good, 2),
      ids(good, Nil, Map.empty, "bad-option", 3),
      ids(good, Seq(good), Map("x" -> good), good, 4)))
    val direct = readAll[Ids](bytes, schema, schema)
    direct shouldBe readAll[Ids](bytes, notEqual(schema), schema)
    direct._1.size shouldBe 4
    direct._1.last shouldBe a[Right[?, ?]]
  }

  test("a failing constructor fails its record only, with the same exception") {
    val schema = AvroSchema[HasPositive]
    val positive = schema.getField("p").schema()
    val bytes = binary(schema, Seq(
      record(schema, "p" -> record(positive, "n" -> 1), "after" -> "a"),
      record(schema, "p" -> record(positive, "n" -> -1), "after" -> "b"),
      record(schema, "p" -> record(positive, "n" -> 2), "after" -> "c")))
    val direct = readAll[HasPositive](bytes, schema, schema)
    direct shouldBe readAll[HasPositive](bytes, notEqual(schema), schema)
    direct._1(1).asInstanceOf[Left[(Class[?], String), ?]].value._2 shouldBe "requirement failed: not positive: -1"
    direct._1(2) shouldBe Right(HasPositive(Positive(2), "c"))
  }

  test("the first failing parameter wins, and defaults replace failing fields") {
    val two = AvroSchema[TwoBad]
    val twoBytes = binary(two, Seq(record(two, "a" -> "bad-a", "b" -> "bad-b"), record(two, "a" -> good, "b" -> good)))
    val twoDirect = readAll[TwoBad](twoBytes, two, two)
    twoDirect shouldBe readAll[TwoBad](twoBytes, notEqual(two), two)
    twoDirect._1.head.toString should include("bad-a")

    val defaults = AvroSchema[Defaults]
    val defaultBytes = binary(defaults, Seq(record(defaults, "a" -> "bad", "b" -> 5, "c" -> "bad")))
    val defaultDirect = readAll[Defaults](defaultBytes, defaults, defaults)
    defaultDirect shouldBe readAll[Defaults](defaultBytes, notEqual(defaults), defaults)
    defaultDirect._1 shouldBe List(Right(Defaults(new UUID(0L, 1L), 5, new UUID(0L, 2L))))
  }

  test("a transient field that requires a missing default fails like the generic path") {
    val schema = SchemaBuilder.record("Strict").namespace(classOf[Strict].getPackageName)
      .fields().requiredInt("n").endRecord()
    val bytes = binary(schema, Seq(record(schema, "n" -> 1), record(schema, "n" -> 2)))
    readAll[Strict](bytes, schema, schema) shouldBe readAll[Strict](bytes, notEqual(schema), schema)
  }

  test("a schema in another field order than the constructor keeps the failure rules") {
    // Writer and reader use this schema, so the stream reads directly, in schema order (c, b, a).
    val schema = SchemaBuilder.record("Reordered").namespace(classOf[Reordered].getPackageName).fields()
      .requiredString("c").requiredString("b").requiredString("a").endRecord()
    schema.getField("c").schema().addProp("logicalType", "uuid")
    val bytes = binary(schema, Seq(
      record(schema, "c" -> good, "b" -> "1", "a" -> "bad"),
      record(schema, "c" -> "bad-c", "b" -> "2", "a" -> "bad-a"),
      record(schema, "c" -> good, "b" -> "3", "a" -> good)))
    val direct = readAll[Reordered](bytes, schema, schema)
    direct shouldBe readAll[Reordered](bytes, notEqual(schema), schema)
    direct._1.head shouldBe Right(Reordered(new UUID(0L, 3L), "1", UUID.fromString(good)))
    direct._1(2) shouldBe Right(Reordered(UUID.fromString(good), "3", UUID.fromString(good)))
  }

  test("truncated and corrupt input raise what the generic path raises") {
    val schema = AvroSchema[Ids]
    val bytes = binary(schema, Seq(record(schema, "first" -> good, "list" -> java.util.List.of(good),
      "map" -> java.util.Map.of("k", good), "option" -> good, "n" -> 1)))
    def failure(bytes: Array[Byte], writer: Schema) =
      outcome(AvroInputStream.binary[Ids].from(bytes).build(writer, schema).iterator.next()).left.map(_._1)
    for (cut <- 1 until bytes.length) {
      val truncated = bytes.take(cut)
      withClue(s"cut at $cut: ") {
        failure(truncated, schema) shouldBe failure(truncated, notEqual(schema))
      }
    }
    // A bad union branch index (the option field) and a negative string length.
    val optionAt = bytes.length - 2 - good.length - 1
    val badIndex = bytes.updated(optionAt, 9.toByte)
    failure(badIndex, schema) shouldBe failure(badIndex, notEqual(schema))
    val badLength = bytes.updated(0, 3.toByte)
    failure(badLength, schema) shouldBe failure(badLength, notEqual(schema))
  }

  test("an invalid enum index fails like the generic path") {
    val schema = AvroSchema[DirectDecodeStreamTest.Painted]
    val bytes = Array[Byte](2 * 7, 2) // enum index 7, then n = 1
    def failure(writer: Schema) =
      outcome(AvroInputStream.binary[DirectDecodeStreamTest.Painted].from(bytes).build(writer, schema).iterator.next())
    failure(schema) shouldBe failure(notEqual(schema))
  }

  test("data streams continue after a bad record exactly as the generic path") {
    val schema = AvroSchema[HasPositive]
    val positive = schema.getField("p").schema()
    val out = new ByteArrayOutputStream()
    val writer = new org.apache.avro.file.DataFileWriter[Any](new GenericDatumWriter[Any](schema)).create(schema, out)
    for (n <- List(1, -1, 2, -2, 3)) writer.append(record(schema, "p" -> record(positive, "n" -> n), "after" -> new Utf8(s"$n")))
    writer.close()
    val bytes = out.toByteArray
    def all(reader: Schema) = (
      drain(AvroInputStream.data[HasPositive].from(bytes).build(schema, reader).iterator),
      AvroInputStream.data[HasPositive].from(bytes).build(schema, reader).tryIterator.toList.map(_.toEither.left.map(_.getMessage)))
    val direct = all(schema)
    direct shouldBe all(notEqual(schema))
    drain(AvroInputStream.data[HasPositive].from(bytes).build.iterator) shouldBe direct._1
    direct._1.size shouldBe 5
  }
}
