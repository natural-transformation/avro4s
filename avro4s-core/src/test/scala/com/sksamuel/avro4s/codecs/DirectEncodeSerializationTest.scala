package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroSchema, DirectWriter, Encoder, ScratchEncoder}
import org.apache.avro.io.{Encoder => AvroEncoder}
import org.apache.avro.util.Utf8
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.nio.ByteBuffer
import scala.util.Using

object DirectEncodeSerializationTest {

  /** A user's encoder with its own direct writer. It keeps the default `writeInUnion`. */
  val customLong: Encoder[Long] = new Encoder[Long] {
    def encode(schema: Schema): Long => AnyRef = value => java.lang.Long.valueOf(value)
    override def directWriter(schema: Schema): DirectWriter[Long] = new DirectWriter[Long] {
      def write(value: Long, out: AvroEncoder): Unit = out.writeLong(value)
    }
  }

  final case class Event(id: Int, amount: Option[Long], tags: Map[String, Int])
  val eventSchema: Schema = AvroSchema[Event]
  val eventEncoder: Encoder[Event] = {
    given Encoder[Long] = customLong
    Encoder[Event]
  }

  sealed trait Shape
  final case class Circle(radius: Long) extends Shape
  final case class Square(side: Int) extends Shape

  /** A user's Circle encoder, with its own direct writer and the default `writeInUnion`. */
  val customCircle: Encoder[Circle] = {
    val derived = Encoder[Circle]
    new Encoder[Circle] {
      def encode(schema: Schema): Circle => AnyRef = derived.encode(schema)
      override def directWriter(schema: Schema): DirectWriter[Circle] = new DirectWriter[Circle] {
        def write(value: Circle, out: AvroEncoder): Unit = out.writeLong(value.radius)
      }
    }
  }
  val shapeSchema: Schema = AvroSchema[Shape]
  val shapeEncoder: Encoder[Shape] = {
    given Encoder[Circle] = customCircle
    Encoder[Shape]
  }
}

/**
  * A prepared direct writer survives Java serialization, also after it used its lazy generic
  * fallback. Scala sets a field to null once the only lazy val that reads it is initialised,
  * so a writer that does not guard against it breaks when it is restored.
  */
class DirectEncodeSerializationTest extends AnyFunSuite with Matchers {

  import DirectEncodeSerializationTest.*

  private def roundTrip[A](value: A): A = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray)))(_.readObject().asInstanceOf[A])
  }

  /** The bytes of one value, or the class and message of the error. */
  private def written[T](writer: DirectWriter[T], value: T): Either[String, Seq[Byte]] = {
    val scratch = new ScratchEncoder(8)
    try {
      writer.write(value, scratch)
      Right(scratch.array.take(scratch.size).toSeq)
    } catch { case e: Exception => Left(e.toString) }
  }

  /** The writer, a copy made before its first use, and a copy made after it must all agree. */
  private def check[T](encoder: Encoder[T], schema: Schema, value: T): Either[String, Seq[Byte]] = {
    val writer = encoder.directWriter(schema)
    val fresh = written(roundTrip(writer), value)
    val original = written(writer, value)
    val used = written(roundTrip(writer), value)
    withClue(s"value $value with schema $schema: ") {
      fresh shouldBe original
      used shouldBe original
    }
    original
  }

  private def works[T](encoder: Encoder[T], schema: Schema, value: T): Unit =
    check(encoder, schema, value) shouldBe Right(DirectEncodeFixtures.genericBytes(encoder, schema, value).toSeq)

  private def fails[T](encoder: Encoder[T], schema: Schema, value: T): Unit =
    check(encoder, schema, value).isLeft shouldBe true

  test("an Option, an Either and a record of a custom direct writer") {
    works(Encoder.given_Encoder_Option[Long](using customLong), SchemaBuilder.unionOf.nullType.and.longType.endUnion, Some(5L))
    works(Encoder.eitherEncoder[String, Long](using Encoder[String], customLong), SchemaBuilder.unionOf.stringType.and.longType.endUnion, Right(5L))
    works(eventEncoder, eventSchema, Event(1, Some(5L), Map("a" -> 1)))
  }

  test("a sealed trait with a subtype of a custom direct writer") {
    works(shapeEncoder, shapeSchema, Circle(7L))
    works(shapeEncoder, shapeSchema, Square(2))
  }

  test("values that fail on the generic path keep their error") {
    fails(Encoder[Option[Int]], SchemaBuilder.unionOf.nullType.and.longType.endUnion, Some(3))
    fails(Encoder[Map[String, Int]], SchemaBuilder.map.values.intType, Map((null: String) -> 1, "a" -> 2))
    fails(Encoder[ByteBuffer], SchemaBuilder.builder.bytesType, null)
    fails(Encoder[Utf8], SchemaBuilder.builder.stringType, null)
    fails(Encoder[String], DirectEncodeNullValueTest.javaStringSchema, null)
  }
}
