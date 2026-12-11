package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.encoders.{MagnoliaDerivedEncoder, MapEncoder, OptionEncoder, RecordEncoder, Tuple2Encoder, Tuple3Encoder, Tuple4Encoder, Tuple5Encoder}
import com.sksamuel.avro4s.{AvroSchema, Encoder, ImmutableRecord}
import org.apache.avro.util.Utf8
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite

/**
  * The encoder classes of records, options, maps and tuples are public and open. A user's
  * subclass that overrides `encode` must be used by binary streams, as by JSON streams.
  */
object DirectEncodeSubclassTest {

  /** Replaces the value before the built-in encoder sees it. */
  private def mapped[T](encode: T => AnyRef)(f: T => T): T => AnyRef = value => encode(f(value))

  class DefaultedOption extends OptionEncoder[Int](Encoder[Int]) {
    override def encode(schema: Schema): Option[Int] => AnyRef = mapped(super.encode(schema))(_.orElse(Some(-1)))
  }

  class UpperCaseKeys extends MapEncoder[Int](Encoder[Int]) {
    override def encode(schema: Schema): Map[String, Int] => AnyRef =
      mapped(super.encode(schema))(_.map((key, value) => key.toUpperCase -> value))
  }

  class Negated2 extends Tuple2Encoder[Int, Int](Encoder[Int], Encoder[Int]) {
    override def encode(schema: Schema): ((Int, Int)) => AnyRef =
      mapped(super.encode(schema))((a, b) => (-a, -b))
  }

  class Negated3 extends Tuple3Encoder[Int, Int, Int](Encoder[Int], Encoder[Int], Encoder[Int]) {
    override def encode(schema: Schema): ((Int, Int, Int)) => AnyRef =
      mapped(super.encode(schema))((a, b, c) => (-a, -b, -c))
  }

  class Negated4 extends Tuple4Encoder[Int, Int, Int, Int](Encoder[Int], Encoder[Int], Encoder[Int], Encoder[Int]) {
    override def encode(schema: Schema): ((Int, Int, Int, Int)) => AnyRef =
      mapped(super.encode(schema))((a, b, c, d) => (-a, -b, -c, -d))
  }

  class Negated5 extends Tuple5Encoder[Int, Int, Int, Int, Int](Encoder[Int], Encoder[Int], Encoder[Int], Encoder[Int], Encoder[Int]) {
    override def encode(schema: Schema): ((Int, Int, Int, Int, Int)) => AnyRef =
      mapped(super.encode(schema))((a, b, c, d, e) => (-a, -b, -c, -d, -e))
  }

  /** A user's own derivation: every record writes its strings in upper case. */
  object UpperCaseRecords extends MagnoliaDerivedEncoder {
    override def join[T](ctx: magnolia1.CaseClass[Encoder, T]): Encoder[T] = new RecordEncoder[T](ctx) {
      override def encode(schema: Schema): T => AnyRef = {
        val encodeT = super.encode(schema)
        value => {
          val record = encodeT(value).asInstanceOf[ImmutableRecord]
          record.copy(values = record.values.map {
            case text: Utf8 => new Utf8(text.toString.toUpperCase)
            case other => other
          })
        }
      }
    }
  }

  final case class Person(id: Int, name: String)
  val personSchema: Schema = AvroSchema[Person]
  val personEncoder: Encoder[Person] = UpperCaseRecords.derived[Person]

  final case class Profile(id: Int, age: Option[Int], scores: Map[String, Int])
  val profileSchema: Schema = AvroSchema[Profile]
  val profileEncoder: Encoder[Profile] = {
    given Encoder[Option[Int]] = new DefaultedOption
    given Encoder[Map[String, Int]] = new UpperCaseKeys
    Encoder[Profile]
  }

  /** The schema of a tuple of Ints. */
  def tupleSchema(arity: Int): Schema =
    (1 to arity).foldLeft(SchemaBuilder.record("Ints").fields())((fields, i) => fields.requiredInt(s"_$i")).endRecord()
}

class DirectEncodeSubclassTest extends AnyFunSuite with StreamParity {

  import DirectEncodeSubclassTest.*

  test("a subclass of OptionEncoder") {
    val schema = SchemaBuilder.unionOf.nullType.and.intType.endUnion
    streamsLikeGenericPath(new DefaultedOption, schema)(Some(5), None)
    byStream(new DefaultedOption, schema)(None).bytes shouldBe Seq[Byte](2, 1)
  }

  test("a subclass of MapEncoder") {
    val schema = SchemaBuilder.map.values.intType
    streamsLikeGenericPath(new UpperCaseKeys, schema)(Map("a" -> 1, "b" -> 2))
    byStream(new UpperCaseKeys, schema)(Map("a" -> 1)).bytes shouldBe Seq[Byte](2, 2, 65, 2, 0)
  }

  test("subclasses of the tuple encoders") {
    streamsLikeGenericPath(new Negated2, tupleSchema(2))((1, 2))
    streamsLikeGenericPath(new Negated3, tupleSchema(3))((1, 2, 3))
    streamsLikeGenericPath(new Negated4, tupleSchema(4))((1, 2, 3, 4))
    streamsLikeGenericPath(new Negated5, tupleSchema(5))((1, 2, 3, 4, 5))
    byStream(new Negated2, tupleSchema(2))((1, 2)).bytes shouldBe Seq[Byte](1, 3)
  }

  test("a subclass of RecordEncoder") {
    streamsLikeGenericPath(personEncoder, personSchema)(Person(1, "abc"))
    byStream(personEncoder, personSchema)(Person(1, "abc")).bytes shouldBe Seq[Byte](2, 6, 65, 66, 67)
  }

  test("a derived record with fields of such encoders") {
    streamsLikeGenericPath(profileEncoder, profileSchema)(Profile(1, None, Map("a" -> 1)), Profile(2, Some(3), Map("k" -> 2, "j" -> 3)))
  }
}
