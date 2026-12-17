package com.sksamuel.avro4s.cats

import _root_.cats.data.{NonEmptyChain, NonEmptyList, NonEmptyVector}
import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.jdk.CollectionConverters.*

object NonEmptyCollectionsTest {
  final case class Item(id: Int, name: String)
  final case class RenamedItems(
    @AvroNamespace("items.list") list: NonEmptyList[Option[Item]],
    @AvroNamespace("items.vector") vector: NonEmptyVector[Option[Item]],
    @AvroNamespace("items.chain") chain: NonEmptyChain[Option[Item]])
  enum Tone { case Soft, Loud }
  final case class Defaults(
    id: Int,
    list: NonEmptyList[Short] = NonEmptyList.of[Short](-1, 10),
    vector: NonEmptyVector[Option[Int]] = NonEmptyVector.of(Some(12), None),
    chain: NonEmptyChain[Item] = NonEmptyChain.of(Item(3, "three"), Item(4, "four")))
}

class NonEmptyCollectionsTest extends AnyFunSuite with Matchers {
  import NonEmptyCollectionsTest.*

  private def roundTrip[T: SchemaFor: Encoder: Decoder](value: T): Unit = {
    val schema = AvroSchema[T]
    for (format <- List(AvroFormat.Binary, AvroFormat.Json, AvroFormat.Data)) {
      val bytes = new ByteArrayOutputStream()
      val output = (format match {
        case AvroFormat.Binary => AvroOutputStream.binary[T]
        case AvroFormat.Json => AvroOutputStream.json[T]
        case AvroFormat.Data => AvroOutputStream.data[T]
      }).to(bytes).build()
      try output.write(value) finally output.close()
      val input = (format match {
        case AvroFormat.Binary => AvroInputStream.binary[T]
        case AvroFormat.Json => AvroInputStream.json[T]
        case AvroFormat.Data => AvroInputStream.data[T]
      }).from(bytes.toByteArray).build(schema, schema)
      try input.iterator.toList shouldBe List(value) finally input.close()
    }
  }

  test("non-empty lists, vectors and chains round trip records") {
    val one = Item(1, "one")
    val two = Item(2, "two")
    roundTrip(NonEmptyList.of(one, two))
    roundTrip(NonEmptyVector.of(one, two))
    roundTrip(NonEmptyChain.of(one, two))
  }

  test("non-empty lists, vectors and chains round trip enum values") {
    roundTrip(NonEmptyList.of(Tone.Soft, Tone.Loud))
    roundTrip(NonEmptyVector.of(Tone.Soft, Tone.Loud))
    roundTrip(NonEmptyChain.of(Tone.Soft, Tone.Loud))
  }

  test("optional records resolve in each collection field's overridden namespace") {
    val item = Item(1, "one")
    val values = List(Some(item), None)
    roundTrip(RenamedItems(NonEmptyList.fromListUnsafe(values),
      NonEmptyVector.fromVectorUnsafe(values.toVector), NonEmptyChain.fromSeq(values).get))
  }

  test("Avro resolves missing non-empty collections from nested schema defaults") {
    val reader = new Schema.Parser().parse(AvroSchema[Defaults].toString)
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val input = AvroInputStream.binary[Defaults](using Decoder[Defaults].strict)
      .from(Array[Byte](2)).build(writer, reader)
    try input.iterator.next() shouldBe Defaults(1) finally input.close()
  }

  test("each decoder prepares its element once with the supplied element schema") {
    val element = Schema.create(Schema.Type.INT)
    element.addProp("test.element", "supplied")
    val schema = Schema.createArray(element)
    var preparations = 0
    given Decoder[Int] = new Decoder[Int] {
      def decode(actual: Schema): Any => Int = {
        actual should be theSameInstanceAs element
        preparations += 1
        value => value.asInstanceOf[Int] + 1
      }
    }
    val list = Decoder[NonEmptyList[Int]].decode(schema)
    val vector = Decoder[NonEmptyVector[Int]].decode(schema)
    val chain = Decoder[NonEmptyChain[Int]].decode(schema)
    preparations shouldBe 3
    for (value <- List(Array[Any](1, 2), List(1, 2).asJava)) {
      list(value).toList shouldBe List(2, 3)
      vector(value).toVector shouldBe Vector(2, 3)
      chain(value).toNonEmptyList.toList shouldBe List(2, 3)
    }
    preparations shouldBe 3
    for (empty <- List(Array.empty[Any], List.empty[Int].asJava)) {
      intercept[Exception](list(empty))
      intercept[Exception](vector(empty))
      intercept[Exception](chain(empty))
    }
  }
}
