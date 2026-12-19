package com.sksamuel.avro4s.cats

import _root_.cats.data.{NonEmptyList, Validated}
import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.jdk.CollectionConverters.*
import scala.util.Using

object SingleSubtypeValidatedTest {
  sealed trait Event
  final case class Created(id: String, amount: Long) extends Event

  enum Size { case Small, Large }
  sealed trait Action
  final case class Resize(size: Size) extends Action

  private val record = SchemaFor.derived[Event].schema
  private val union = Schema.createUnion(record)

  /** The workaround of docs/codec-migration.md for 5.2.0 to 5.5.0. */
  object PinnedEvent {
    private val recordEncoder = Encoder.derived[Event]
    private val recordDecoder = Decoder.derived[Event]
    private def branchOf(s: Schema): Schema = if (s == union) s.getTypes.get(0) else s

    given SchemaFor[Event] = SchemaFor[Event](union)
    given Encoder[Event] = new Encoder[Event] {
      override def encode(s: Schema): Event => AnyRef = recordEncoder.encode(branchOf(s))
    }
    given Decoder[Event] = new Decoder[Event] {
      override def decode(s: Schema): Any => Event = recordDecoder.decode(branchOf(s))
    }
  }

  private val created: Event = Created("a", 7L)
}

/**
  * A sealed trait with one record subtype as the payload of a Validated. The payload decoder is
  * called with the schema of the data and with the derived one, so both can be the bare record of
  * 5.2.0 or the one-branch union of 5.1.0.
  */
class SingleSubtypeValidatedTest extends AnyFunSuite with Matchers {
  import SingleSubtypeValidatedTest.*

  /** The schema of `Validated[String, T]` with another payload in the Valid wrapper. */
  private def wire(derived: Schema, payload: Schema): Schema = {
    val wrapper = derived.getTypes.get(1)
    val valid = Schema.createRecord(wrapper.getName, null, wrapper.getNamespace, false,
      List(new Schema.Field("value", payload)).asJava)
    Schema.createUnion(derived.getTypes.get(0), valid)
  }

  private def check[T](derived: Schema, encoder: Encoder[Validated[String, T]], decoder: Decoder[Validated[String, T]])
                      (value: T, payloads: (Schema, List[Int])*): Unit =
    for ((payload, bytes) <- payloads) withClue(s"$payload: ") {
      val schema = wire(derived, payload)
      val expected = (2 :: bytes).map(_.toByte)
      val out = new ByteArrayOutputStream()
      Using.resource(AvroOutputStream.binary(schema, encoder).to(out).build())(_.write(Validated.Valid(value)))
      out.toByteArray.toList shouldBe expected
      // With the schema of the data on both sides, and resolved to the derived schema.
      for (reader <- List(schema, derived); read <- List(decoder, decoder.strict))
        Using.resource(AvroInputStream.binary(using read).from(expected.toArray).build(schema, reader))(
          _.iterator.take(2).toList) shouldBe List(Validated.Valid(value))
      // A raw record can have another layout than the schema that the decoder is prepared with.
      val raw = encoder.encode(schema)(Validated.Valid(value))
      decoder.decode(derived)(raw) shouldBe Validated.Valid(value)
    }

  private def checkAll(using SchemaFor[Event], Encoder[Event], Decoder[Event]): Unit = {
    check(AvroSchema[Validated[String, Event]], Encoder[Validated[String, Event]], Decoder[Validated[String, Event]])(
      created, record -> List(2, 'a', 14), union -> List(0, 2, 'a', 14))
    check(AvroSchema[Validated[String, List[Event]]], Encoder[Validated[String, List[Event]]], Decoder[Validated[String, List[Event]]])(
      List(created), Schema.createArray(record) -> List(2, 2, 'a', 14, 0), Schema.createArray(union) -> List(2, 0, 2, 'a', 14, 0))
    check(AvroSchema[Validated[String, NonEmptyList[Event]]], Encoder[Validated[String, NonEmptyList[Event]]],
      Decoder[Validated[String, NonEmptyList[Event]]])(NonEmptyList.one(created),
      Schema.createArray(record) -> List(2, 2, 'a', 14, 0), Schema.createArray(union) -> List(2, 0, 2, 'a', 14, 0))
  }

  test("the workaround writes and reads a payload in both layouts") {
    import PinnedEvent.given
    AvroSchema[Validated[String, Event]].getTypes.get(1).getField("value").schema() shouldBe union
    checkAll
  }

  test("the derived codecs write and read a payload in both layouts") {
    AvroSchema[Validated[String, Event]].getTypes.get(1).getField("value").schema() shouldBe record
    checkAll
  }

  test("the derived codecs do so too with the old layout as the derived schema") {
    given SchemaFor[Event] = SchemaFor[Event](union)
    AvroSchema[Validated[String, Event]].getTypes.get(1).getField("value").schema() shouldBe union
    checkAll
  }

  test("a nested enum keeps its symbol across both payload layouts when the wire order is reversed") {
    type Result = Validated[String, Action]
    val action = AvroSchema[Action]
    val size = AvroSchema[Size]
    val reversed = Schema.createEnum(size.getName, null, size.getNamespace, java.util.List.of("Large", "Small"))
    val bare = Schema.createRecord(action.getFullName, null, null, false,
      java.util.List.of(new Schema.Field("size", reversed)))
    val wrapped = Schema.createUnion(bare)

    for (schema <- List(action, Schema.createUnion(action))) withClue(s"derived $schema: ") {
      given SchemaFor[Action] = SchemaFor[Action](schema)
      val derived = AvroSchema[Result]
      val encoder = Encoder[Result]
      val decoder = Decoder[Result]
      check(derived, encoder, decoder)(Resize(Size.Small), bare -> List(2), wrapped -> List(0, 2))
      check(derived, encoder, decoder)(Resize(Size.Large), bare -> List(0), wrapped -> List(0, 0))
    }
  }
}
