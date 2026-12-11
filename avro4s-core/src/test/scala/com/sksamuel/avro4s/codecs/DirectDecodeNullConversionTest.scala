package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Conversion, LogicalType, Schema, SchemaBuilder}
import org.scalatest.Outcome
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object DirectDecodeNullConversionTest {
  case class Person(age: Option[Int], name: Option[String], n: Int)

  /** Reads 0 and the empty text as null: "no value". */
  val emptyIsNull = "direct-decode-test-empty-is-null"
  val readingEmptyAsNull: Conversion[AnyRef] = new Conversion[AnyRef] {
    override def getConvertedType: Class[AnyRef] = classOf[AnyRef]
    override def getLogicalTypeName: String = emptyIsNull
    override def fromInt(value: Integer, schema: Schema, tpe: LogicalType): AnyRef = if (value == 0) null else value
    override def fromCharSequence(value: CharSequence, schema: Schema, tpe: LogicalType): AnyRef =
      if (value.isEmpty) null else value
  }
}

/** A registered conversion may turn a value into null. In an Option, that value is None. */
class DirectDecodeNullConversionTest extends AnyFunSuite with Matchers {
  import DirectDecodeNullConversionTest.*
  import DirectDecodeSupport.*

  override def withFixture(test: NoArgTest): Outcome =
    withConversions(readingEmptyAsNull)(super.withFixture(test))

  private def emptyIsNullSchema(tpe: Schema.Type): Schema = new LogicalType(emptyIsNull).addToSchema(Schema.create(tpe))
  private val nullSchema = Schema.create(Schema.Type.NULL)
  private val ints = emptyIsNullSchema(Schema.Type.INT)
  private val strings = emptyIsNullSchema(Schema.Type.STRING)

  test("an option whose value is converted to null is None") {
    // Null comes first in one union, and last in the other.
    val schema = SchemaBuilder.record("Person").fields()
      .name("age").`type`(Schema.createUnion(nullSchema, ints)).noDefault()
      .name("name").`type`(Schema.createUnion(strings, nullSchema)).noDefault()
      .requiredInt("n")
      .endRecord()
    def person(age: Int, name: String) = rawBytes { e =>
      e.writeIndex(1); e.writeInt(age); e.writeIndex(0); e.writeString(name); e.writeInt(7)
    }
    val nobody = rawBytes { e => e.writeIndex(0); e.writeIndex(1); e.writeInt(8) }
    val decoder = Decoder[Person]
    val people = List(person(5, "Ann"), person(0, "Bob"), person(6, ""), nobody)
    people.foreach { bytes =>
      val (generic, direct) = bothOutcomes(decoder, schema, bytes)
      direct shouldBe generic
    }
    val bytes = people.reduce(_ ++ _)
    AvroInputStream.binary[Person](using decoder).from(bytes).build(schema, schema).iterator.toList shouldBe
      List(Person(Some(5), Some("Ann"), 7), Person(None, Some("Bob"), 7), Person(Some(6), None, 7), Person(None, None, 8))
  }

  test("a list of options whose values are converted to null") {
    val schema = SchemaBuilder.array().items(Schema.createUnion(nullSchema, ints))
    val bytes = rawBytes { e =>
      e.writeLong(3L)
      Seq(5, 0, 6).foreach { i => e.writeIndex(1); e.writeInt(i) }
      e.writeLong(0L)
    }
    val (generic, direct) = bothOutcomes(Decoder[List[Option[Int]]], schema, bytes)
    direct shouldBe generic
    direct shouldBe (Right(normalize(List(Some(5), None, Some(6)))), 0)
  }
}
