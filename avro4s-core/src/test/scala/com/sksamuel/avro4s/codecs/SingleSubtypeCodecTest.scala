package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.{MagnoliaDerivedDecoder, RecordDecoder}
import com.sksamuel.avro4s.encoders.{MagnoliaDerivedEncoder, RecordEncoder}
import magnolia1.CaseClass
import org.apache.avro.{AvroTypeException, Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, EOFException, ObjectInputStream, ObjectOutputStream}
import scala.util.Using

object SingleSubtypeCodecTest {
  sealed trait Plain
  final case class PlainOne(x: Int) extends Plain

  // Names that Avro does not allow as they are, and an annotation that the subtype inherits.
  @AvroNamespace("na-med.sp ace") sealed trait Inherited
  @AvroName("foo-bar") final case class InheritedOne(x: Int) extends Inherited
  sealed trait Renamed
  @AvroName("Other") final case class RenamedOne(x: Int) extends Renamed
  sealed trait Own
  @AvroNamespace("own.space") final case class OwnOne(x: Int) extends Own
  @AvroNamespace("") sealed trait NoNamespace
  final case class NoNamespaceOne(x: Int) extends NoNamespace
  sealed trait Generic[T]
  final case class GenericOne[T](value: T) extends Generic[T]
  sealed trait Erased[T]
  @AvroErasedName final case class ErasedOne[T](value: T) extends Erased[T]
  sealed trait Outer
  sealed trait Inner extends Outer
  final case class Leaf(x: Int) extends Inner

  @AvroUnion sealed trait OneObject
  case object TheObject extends OneObject
  @AvroUnion enum OneCase { case Only(x: Int) }

  sealed trait Checked
  final case class Positive(n: Int) extends Checked { require(n >= 0, "negative") }
  final case class CheckedBox(value: Checked = Positive(99), tail: Int)
  final case class RenamedBox(value: Renamed = RenamedOne(1), tail: Int)
  final case class OtherNamespace(@AvroNamespace("other") value: Plain, tail: Int)

  /** The derivation of avro4s with a subclass of its record codecs. */
  object OwnDecoders extends MagnoliaDerivedDecoder {
    final class Own[T](ctx: CaseClass[Decoder, T]) extends RecordDecoder[T](ctx)
    override def join[T](ctx: CaseClass[Decoder, T]): Decoder[T] = new Own(ctx)
  }
  object OwnEncoders extends MagnoliaDerivedEncoder {
    final class Own[T](ctx: CaseClass[Encoder, T]) extends RecordEncoder[T](ctx)
    override def join[T](ctx: CaseClass[Encoder, T]): Encoder[T] = new Own(ctx)
  }
}

/** Which codecs accept a one-branch union, for which unions, and what a failure leaves behind. */
class SingleSubtypeCodecTest extends AnyFunSuite with StreamParity {
  import DirectDecodeSupport.{bothOutcomes, bothStreams, outcome, outcomes}
  import SingleSubtypeCodecTest.*

  private val record = AvroSchema[Plain]
  private val union = Schema.createUnion(record)
  private val string = Schema.create(Schema.Type.STRING)
  private val nullSchema = Schema.create(Schema.Type.NULL)

  /** Checks that Avro itself reads the record from the bytes after the index, which is a zero. */
  private def accepted[T](value: T, name: String)(using schemaFor: SchemaFor[T], encoder: Encoder[T], decoder: Decoder[T]): Unit = {
    schemaFor.schema.getFullName shouldBe name
    val one = Schema.createUnion(schemaFor.schema)
    streamsLikeGenericPath(encoder, one)(value, value)
    val bytes = DirectDecodeSupport.write(encoder, one, value)
    bytes.head shouldBe 0
    bytes.tail shouldBe DirectDecodeSupport.write(encoder, schemaFor.schema, value)
    DirectDecodeSupport.generic(decoder, one, bytes) shouldBe value
    DirectDecodeSupport.direct(decoder, one, bytes) shouldBe value
  }

  private val here = "com.sksamuel.avro4s.codecs.SingleSubtypeCodecTest"

  test("the branch is found by the name of the derived record") {
    accepted[Plain](PlainOne(3), s"$here.PlainOne")
    accepted[Inherited](InheritedOne(3), "named.space.foobar")
    accepted[Own](OwnOne(3), "own.space.OwnOne")
    accepted[NoNamespace](NoNamespaceOne(3), "NoNamespaceOne")
  }

  test("the branch of a generic subtype") {
    accepted[Generic[Int]](GenericOne(3), s"$here.GenericOne__Int")
    accepted[Generic[String]](GenericOne("a"), s"$here.GenericOne__String")
    accepted[Erased[Int]](ErasedOne(3), s"$here.ErasedOne")
  }

  test("the only leaf of nested sealed traits") {
    // Magnolia flattens the hierarchy, so the one subtype of Outer is Leaf.
    accepted[Outer](Leaf(3), s"$here.Leaf")
    accepted[Inner](Leaf(3), s"$here.Leaf")
  }

  // ---- everything else stays with the record codec ----

  private def renamed(name: String, namespace: String): Schema =
    SchemaBuilder.record(name).namespace(namespace).fields().requiredInt("x").endRecord()

  test("any other schema is accepted or refused as by the codec of the subtype") {
    val schemas = List(record, null, string, nullSchema,
      Schema.createUnion(string), Schema.createUnion(nullSchema), Schema.createUnion(java.util.List.of[Schema]()),
      Schema.createUnion(nullSchema, record), Schema.createUnion(record, nullSchema), Schema.createUnion(record, string),
      renamed("PlainOne", "elsewhere"), Schema.createUnion(renamed("PlainOne", "elsewhere")),
      Schema.createUnion(renamed("Other", record.getNamespace)),
      Schema.createUnion(Schema.createEnum(record.getName, null, record.getNamespace, java.util.List.of("A"))),
      Schema.createUnion(Schema.createFixed(record.getName, null, record.getNamespace, 4)))
    for (schema <- schemas) withClue(s"$schema: ") {
      def same(one: => Any, subtype: => Any): Unit =
        outcome(one).map(_ => "prepared") shouldBe outcome(subtype).map(_ => "prepared")
      same(Decoder[Plain].decode(schema), Decoder[PlainOne].decode(schema))
      same(Decoder[Plain].directReader(schema), Decoder[PlainOne].directReader(schema))
      same(Encoder[Plain].encode(schema), Encoder[PlainOne].encode(schema))
      same(Encoder[Plain].directWriter(schema), Encoder[PlainOne].directWriter(schema))
    }
    // The subtype's own codec was never derived as a union.
    outcome(Decoder[PlainOne].decode(union)).isLeft shouldBe true
    outcome(Encoder[PlainOne].encode(union)).isLeft shouldBe true
  }

  private def refuses(decoder: Decoder[?], schema: Schema): Unit = {
    intercept[IllegalArgumentException](decoder.decode(schema))
    intercept[IllegalArgumentException](decoder.directReader(schema))
  }

  private def refuses(encoder: Encoder[?], schema: Schema): Unit = {
    intercept[org.apache.avro.AvroRuntimeException](encoder.encode(schema))
    intercept[org.apache.avro.AvroRuntimeException](encoder.directWriter(schema))
  }

  test("a custom codec of the subtype sees the union itself, and the other side still accepts it") {
    val (encoder, decoder) = (Encoder[PlainOne], Decoder[PlainOne])
    for (custom <- List(decoder.map[PlainOne](identity), decoder.strict, new Decoder.Delegating(decoder) {})) {
      given Decoder[PlainOne] = custom
      refuses(Decoder.derived[Plain], union)
      streamsLikeGenericPath(Encoder.derived[Plain], union)(PlainOne(3))
    }
    for (custom <- List(encoder.contramap[PlainOne](identity), new Encoder.Delegating(encoder) {})) {
      given Encoder[PlainOne] = custom
      refuses(Encoder.derived[Plain], union)
      DirectDecodeSupport.direct(Decoder.derived[Plain], union, Array[Byte](0, 6)) shouldBe PlainOne(3)
    }
  }

  test("a subclass of a record codec is not wrapped") {
    given decoder: Decoder[PlainOne] = OwnDecoders.derived[PlainOne]
    given encoder: Encoder[PlainOne] = OwnEncoders.derived[PlainOne]
    Decoder.derived[Plain] should be theSameInstanceAs decoder
    Encoder.derived[Plain] should be theSameInstanceAs encoder
    refuses(decoder, union)
    refuses(encoder, union)
  }

  test("a codec of the subtype that is not initialised yet does not fail the derivation") {
    // For example two strict vals of an object in the wrong order. 5.5.0 gives null as well.
    {
      given Decoder[PlainOne] = null
      Decoder.derived[Plain] shouldBe null
    }
    given Encoder[PlainOne] = null
    Encoder.derived[Plain] shouldBe null
  }

  test("an object and an enum with @AvroUnion never had a one-branch union, so their codecs are not wrapped") {
    Decoder[OneObject] shouldBe a[RecordDecoder[?]]
    Encoder[OneObject] shouldBe a[RecordEncoder[?]]
    Decoder[OneCase] shouldBe a[RecordDecoder[?]]
    Encoder[OneCase] shouldBe a[RecordEncoder[?]]
    refuses(Encoder[OneObject], Schema.createUnion(AvroSchema[OneObject]))
    refuses(Decoder[OneCase], Schema.createUnion(AvroSchema[OneCase]))
    refuses(Encoder[OneCase], Schema.createUnion(AvroSchema[OneCase]))
  }

  test("a namespace on the field gives the branch another name, which the writer refuses") {
    given SchemaFor[Plain] = SchemaFor[Plain](union)
    val schema = AvroSchema[OtherNamespace]
    schema.getField("value").schema().getTypes.get(0).getFullName shouldBe "other.PlainOne"
    intercept[org.apache.avro.AvroRuntimeException](Encoder[OtherNamespace].encode(schema)).getMessage should startWith("Not a record")
    // The record around it retries a failed field without its union, so it can read such data.
    DirectDecodeSupport.direct(Decoder[OtherNamespace], schema, Array[Byte](0, 6, 8)) shouldBe OtherNamespace(PlainOne(3), 4)
  }

  test("a default of a renamed subtype needs withEncoderDefaults, as the migration guide says") {
    val one = Schema.createUnion(SchemaFor.derived[Renamed].schema)
    def derive(using SchemaFor[Renamed]): Schema = AvroSchema[RenamedBox]
    intercept[AvroTypeException](derive(using SchemaFor[Renamed](one))).getMessage should include("withEncoderDefaults")

    val schema = derive(using SchemaFor[Renamed](one).withEncoderDefaults)
    schema.getField("value").schema() shouldBe one
    schema.getField("value").defaultVal() shouldBe java.util.Map.of("x", 1)
    val value = RenamedBox(RenamedOne(3), 4)
    val bytes = DirectDecodeSupport.write(Encoder[RenamedBox], schema, value)
    bytes shouldBe Array[Byte](0, 6, 8)
    DirectDecodeSupport.direct(Decoder[RenamedBox], schema, bytes) shouldBe value
  }

  // ---- failures ----

  private val checked = Schema.createUnion(AvroSchema[Checked])
  private val box: Schema = {
    given SchemaFor[Checked] = SchemaFor[Checked](checked)
    AvroSchema[CheckedBox]
  }

  test("a wrong index and the end of the input are errors of Avro, with no bytes read after them") {
    for (bytes <- List(Array[Byte](2, 6), Array[Byte](1, 6), Array[Byte](0), Array.emptyByteArray); strict <- List(false, true)) {
      val decoder = if (strict) Decoder[Checked].strict else Decoder[Checked]
      val (generic, direct) = bothOutcomes(decoder, checked, bytes)
      direct shouldBe generic
    }
    val reader = Decoder[Checked].directReader(checked)
    def failure(bytes: Byte*) = intercept[Exception](
      reader.read(org.apache.avro.io.DecoderFactory.get().binaryDecoder(bytes.toArray, null)))
    failure(2, 6) shouldBe an[AvroTypeException]
    failure(1, 6) shouldBe an[AvroTypeException]
    failure(0) shouldBe an[EOFException]
    // The conversion fails after the datum is read, so a reader around it can go on.
    failure(0, 1) shouldBe a[DirectDecodingFailure]
  }

  test("a default replaces a failed conversion and never a broken index") {
    val decoder = Decoder[CheckedBox]
    def streams(decoder: Decoder[CheckedBox], bytes: Int*) = {
      val (generic, direct) = bothStreams(decoder, box, bytes.map(_.toByte).toArray)
      direct shouldBe generic
      direct
    }
    def read(values: CheckedBox*) = values.toList.map(value => Right(DirectDecodeSupport.normalize(value)))
    // -1 and then 3, as the value of two records with the tails 3 and 4.
    streams(decoder, 0, 1, 6, 0, 6, 8) shouldBe read(CheckedBox(Positive(99), 3), CheckedBox(Positive(3), 4))
    val strict = streams(decoder.strict, 0, 1, 6, 0, 6, 8)
    strict.head shouldBe Left((classOf[IllegalArgumentException], "requirement failed: negative"))
    strict.tail shouldBe read(CheckedBox(Positive(3), 4))
    for (index <- List(1, 2)) streams(decoder, index, 6, 8).head match {
      case Left((error, message)) =>
        error shouldBe classOf[AvroTypeException]
        message.toString should startWith("Union branch index out of range")
      case other => fail(s"read $other")
    }
    streams(decoder, 0).head shouldBe Left((classOf[EOFException], null))
  }

  test("a failed conversion in a list and in consecutive events leaves the next datum readable") {
    val list = Decoder[List[Checked]]
    val items = Schema.createArray(checked)
    // [1, -1, 2] and then [3].
    val (generic, direct) = bothStreams(list, items, Array[Byte](6, 0, 2, 0, 1, 0, 4, 0, 2, 0, 6, 0))
    direct shouldBe generic
    direct shouldBe List(Left((classOf[IllegalArgumentException], "requirement failed: negative")),
      Right(DirectDecodeSupport.normalize(List(Positive(3)))))

    val events = AvroInputStream.binary[Checked].from(Array[Byte](0, 2, 0, 1, 0, 4)).build(checked, checked)
    outcomes(events.iterator) match {
      case List(Right(_), Left((error, _)), Right(_)) => error shouldBe classOf[IllegalArgumentException]
      case other => fail(s"read $other")
    }
  }

  test("a null value fails as on the generic path, and writes nothing") {
    streamsLikeGenericPath(Encoder[Plain], union)(PlainOne(1), null, PlainOne(2))
    streamsLikeGenericPath(Encoder[List[Plain]], Schema.createArray(union))(List(PlainOne(1)), List(null), Nil)
    byStream(Encoder[Plain], union)(null) shouldBe byStream(Encoder[PlainOne], record)(null)
  }

  // ---- Java serialization ----

  private def copy[A](value: A): A = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray)))(_.readObject().asInstanceOf[A])
  }

  test("codecs and what they prepare survive Java serialization, before and after use") {
    val value = PlainOne(3)
    for (schema <- List(record, union); encoder <- List(Encoder[Plain], copy(Encoder[Plain])); decoder <- List(Decoder[Plain], copy(Decoder[Plain]))) {
      val (encode, decode) = (encoder.encode(schema), decoder.decode(schema))
      val (writer, reader) = (encoder.directWriter(schema), decoder.directReader(schema))
      val expected = DirectDecodeSupport.write(encoder, schema, value).toSeq
      def check(encode: Plain => AnyRef, decode: Any => Plain, writer: DirectWriter[Plain], reader: DirectReader[Plain]): Unit = {
        encode(value).asInstanceOf[ImmutableRecord].getSchema shouldBe record
        decode(encode(value)) shouldBe value
        DirectDecodeSupport.rawBytes(writer.write(value, _)).toSeq shouldBe expected
        reader.read(org.apache.avro.io.DecoderFactory.get().binaryDecoder(expected.toArray, null)) shouldBe value
      }
      check(copy(encode), copy(decode), copy(writer), copy(reader))
      check(encode, decode, writer, reader)
      check(copy(encode), copy(decode), copy(writer), copy(reader))
    }
  }
}
