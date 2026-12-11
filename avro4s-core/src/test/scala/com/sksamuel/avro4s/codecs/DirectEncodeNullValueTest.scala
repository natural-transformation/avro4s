package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroSchema, Encoder}
import org.apache.avro.util.Utf8
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite

import java.nio.ByteBuffer

/**
  * Nulls and boxes of a wrong class get into Scala values through Java code and unchecked
  * casts. A stream must treat them as the generic path does, and after a failed write its
  * output must be what the generic path leaves.
  */
object DirectEncodeNullValueTest {

  final case class Message(id: Int, payload: Option[ByteBuffer], note: Option[Utf8], end: String)
  val messageSchema: Schema = AvroSchema[Message]
  val messageEncoder: Encoder[Message] = Encoder[Message]

  final case class Numbers(id: Int, ints: List[Int], flags: Vector[Boolean], end: String)
  val numbersSchema: Schema = AvroSchema[Numbers]
  val numbersEncoder: Encoder[Numbers] = Encoder[Numbers]

  final case class Box[T](before: Int, value: T, end: String)
  val boxSchema: Schema = AvroSchema[Box[Int]]
  val boxEncoder: Encoder[Box[Int]] = Encoder[Box[Int]]

  final case class Tagged(id: Int, tags: Map[String, Int], end: String)
  val taggedSchema: Schema = AvroSchema[Tagged]
  val taggedEncoder: Encoder[Tagged] = Encoder[Tagged]

  /** A string schema as Java tooling writes it: values are java.lang.Strings. */
  def javaStringSchema: Schema = {
    val schema = SchemaBuilder.builder.stringType
    schema.addProp("avro.java.string", "String")
    schema
  }
}

class DirectEncodeNullValueTest extends AnyFunSuite with StreamParity {

  import DirectEncodeNullValueTest.*

  private val nullable = SchemaBuilder.unionOf.nullType

  // ---- Some(null) of a type whose encoder passes the value through ----

  test("Some(null) of a ByteBuffer, a Utf8 and a Java string is written as null") {
    val buffer = ByteBuffer.wrap(Array[Byte](1, 2))
    streamsLikeGenericPath(Encoder[Option[ByteBuffer]], nullable.and.bytesType.endUnion)(Some(buffer), Some(null), None, Some(buffer))
    streamsLikeGenericPath(Encoder[Option[Utf8]], nullable.and.stringType.endUnion)(Some(new Utf8("a")), Some(null), Some(new Utf8("b")))
    val nullableJavaString = Schema.createUnion(Schema.create(Schema.Type.NULL), javaStringSchema)
    streamsLikeGenericPath(Encoder[Option[String]], nullableJavaString)(Some("a"), Some(null), Some("b"))
    byStream(Encoder[Option[String]], nullableJavaString)(Some(null)).bytes shouldBe Seq[Byte](0)
  }

  test("Some(null) in a record field does not damage the records around it") {
    streamsLikeGenericPath(messageEncoder, messageSchema)(
      Message(1, None, None, "a"), Message(2, Some(null), Some(null), "b"), Message(3, None, Some(new Utf8("n")), "c"))
  }

  test("Left(null) that no branch accepts fails and writes nothing") {
    streamsLikeGenericPath(Encoder[Either[Utf8, Boolean]], SchemaBuilder.unionOf.stringType.and.booleanType.endUnion)(
      Left(new Utf8("a")), Left(null), Right(true))
    streamsLikeGenericPath(Encoder[Either[ByteBuffer, Int]], SchemaBuilder.unionOf.bytesType.and.intType.endUnion)(
      Left(null), Right(1))
  }

  test("a null ByteBuffer, Utf8 or Java string outside a union fails as on the generic path") {
    streamsLikeGenericPath(Encoder[ByteBuffer], SchemaBuilder.builder.bytesType)(null, ByteBuffer.wrap(Array[Byte](1)))
    streamsLikeGenericPath(Encoder[Utf8], SchemaBuilder.builder.stringType)(null, new Utf8("a"))
    streamsLikeGenericPath(Encoder[String], javaStringSchema)(null, "a")
    // After a first element, so that some bytes were written before the failure.
    streamsLikeGenericPath(Encoder[List[ByteBuffer]], SchemaBuilder.array.items.bytesType)(List(ByteBuffer.wrap(Array[Byte](1)), null))
    streamsLikeGenericPath(Encoder[List[Utf8]], SchemaBuilder.array.items.stringType)(List(new Utf8("a"), null))
    streamsLikeGenericPath(Encoder[List[String]], SchemaBuilder.array.items(javaStringSchema))(List("a", null))
  }

  // ---- boxes ----

  test("a null box writes zero or false") {
    val ints = List[Integer](1, null, 3).asInstanceOf[List[Int]]
    streamsLikeGenericPath(Encoder[List[Int]], SchemaBuilder.array.items.intType)(ints)
    val longs = Map[String, java.lang.Long]("a" -> 1L, "b" -> null).asInstanceOf[Map[String, Long]]
    streamsLikeGenericPath(Encoder[Map[String, Long]], SchemaBuilder.map.values.longType)(longs)
    val doubles = Vector[java.lang.Double](1.5, null).asInstanceOf[Vector[Double]]
    streamsLikeGenericPath(Encoder[Vector[Double]], SchemaBuilder.array.items.doubleType)(doubles)
    val flag = Some(null).asInstanceOf[Option[Boolean]]
    streamsLikeGenericPath(Encoder[Option[Boolean]], nullable.and.booleanType.endUnion)(flag, Some(true))
    val number = Some(null).asInstanceOf[Option[Int]]
    streamsLikeGenericPath(Encoder[Option[Int]], nullable.and.intType.endUnion)(Some(1), number, Some(2))
    byStream(Encoder[List[Int]], SchemaBuilder.array.items.intType)(ints).bytes shouldBe Seq[Byte](6, 2, 0, 6, 0)
  }

  test("null boxes in record fields") {
    val flags = Vector[java.lang.Boolean](true, null).asInstanceOf[Vector[Boolean]]
    streamsLikeGenericPath(numbersEncoder, numbersSchema)(Numbers(1, List[Integer](1, null).asInstanceOf[List[Int]], flags, "end"))
    val missing = new java.util.HashMap[String, Int]().get("missing")
    val box = Box[Any](1, null, "end").asInstanceOf[Box[Int]]
    missing shouldBe 0
    streamsLikeGenericPath(boxEncoder, boxSchema)(box, Box(2, 7, "end"))
  }

  test("a box of another class fails and writes nothing") {
    val wrong = List[Any](1L << 40, 2.5).asInstanceOf[List[Int]]
    streamsLikeGenericPath(Encoder[List[Int]], SchemaBuilder.array.items.intType)(List(1), wrong, List(2))
    byStream(Encoder[List[Int]], SchemaBuilder.array.items.intType)(wrong).outcomes shouldBe Seq(classOf[ClassCastException].getName)
    streamsLikeGenericPath(Encoder[Option[Long]], nullable.and.longType.endUnion)(Some(7).asInstanceOf[Option[Long]])
    streamsLikeGenericPath(Encoder[Option[Boolean]], nullable.and.booleanType.endUnion)(Some("true").asInstanceOf[Option[Boolean]])
  }

  // ---- null map keys ----

  test("a map with a null key fails as on the generic path, small and large, first and last") {
    val entries = (0 until 20).map(i => s"key-$i" -> i)
    val nullKey = (null: String) -> 99
    for (size <- Seq(0, 1, 3, 4, 7, 8, 9, 20)) {
      val map = entries.take(size).toMap
      streamsLikeGenericPath(Encoder[Map[String, Int]], SchemaBuilder.map.values.intType)(map, map + nullKey, Map(nullKey) ++ map, map)
    }
  }

  test("a null key in a record's map leaves the stream as the generic path leaves it") {
    streamsLikeGenericPath(taggedEncoder, taggedSchema)(
      Tagged(1, Map("a" -> 1), "end"), Tagged(2, Map("a" -> 1, (null: String) -> 2), "end"), Tagged(3, Map.empty, "end"))
  }
}
