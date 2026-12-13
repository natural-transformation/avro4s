package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes}
import org.apache.avro.{AvroTypeException, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.time.LocalDate
import scala.util.Using

object CompositeDefaultUpgradeTest {
  sealed trait Pay
  @AvroName("ZCard") case class Card(amount: Int) extends Pay
  case class Cash(count: Int) extends Pay
  enum Tone { case Low, High }
  case class WithList(xs: Option[List[Int]] = Some(List(1)))
  case class WithTone(t: Option[Tone] = Some(Tone.High))
  case class Inner(a: Int, s: String)
  @AvroName("Wire") case class Named(s: String)

  case class Required(id: Int,
                      @AvroNoDefault pay: Pay = Card(1),
                      @AvroNoDefault optional: Option[Pay] = Some(Card(1)),
                      @AvroNoDefault list: WithList = WithList(None),
                      @AvroNoDefault tone: WithTone = WithTone(None),
                      @AvroNoDefault text: Either[Tone, String] = Right("x"),
                      @AvroNoDefault record: Either[Inner, Named] = Right(Named("n")))

  val alternate = Required(9, Cash(2), None, WithList(Some(Nil)), WithTone(Some(Tone.Low)),
    Left(Tone.Low), Left(Inner(2, "c")))

  case class Payment(pay: Pay = Card(1))
  case class OptionalPayment(@AvroName("payment") pay: Option[Pay] = Some(Card(1)))
  case class ListDefault(items: WithList = WithList(None))
  case class EnumDefault(tone: WithTone = WithTone(None))
  case class EnumLeft(choice: Either[Tone, String] = Right("x"))
  case class RecordLeft(choice: Either[Inner, Named] = Right(Named("n")))
  case class FarDate(day: LocalDate = LocalDate.MAX)

  sealed trait Entry
  case class Wrapped(n: Int) extends Entry
  case class Other(text: String) extends Entry
  case class Container(value: Wrapped, label: String = "kept")

  // The field's schema is serializable, but deriving it needs a live object.
  given SchemaFor[Wrapped] = new SchemaFor[Wrapped] {
    private val lock = new Object()
    override def schema: Schema = lock.synchronized {
      SchemaBuilder.record("Wrapped").fields().requiredInt("n").endRecord()
    }
  }

  def serialize(value: AnyRef): Array[Byte] = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    bytes.toByteArray
  }

  def restore[T](bytes: Array[Byte]): SchemaFor[T] =
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes)))(_.readObject().asInstanceOf[SchemaFor[T]])
}

class CompositeDefaultUpgradeTest extends AnyFunSuite with Matchers {
  import CompositeDefaultUpgradeTest.{given, *}

  private def rejected(field: String)(schema: => Schema): AvroTypeException = {
    val error = intercept[AvroTypeException](schema)
    error.getMessage should include(field)
    error.getMessage should include("@AvroNoDefault")
    error
  }

  test("a renamed record default identifies the containing field after union ordering") {
    val error = rejected("Payment.pay")(AvroSchema[Payment])
    error.getMessage should include("ZCard")
    error.getCause shouldBe a[AvroTypeException]
  }

  test("a renamed optional record default reports the Avro field name") {
    rejected("OptionalPayment.payment")(AvroSchema[OptionalPayment])
  }

  test("a nested None behind a collection or enum and a Right behind an enum or record are rejected") {
    rejected("ListDefault.items")(AvroSchema[ListDefault])
    rejected("EnumDefault.tone")(AvroSchema[EnumDefault])
    rejected("EnumLeft.choice")(AvroSchema[EnumLeft])
    rejected("RecordLeft.choice")(AvroSchema[RecordLeft])
  }

  test("an epoch day outside the Avro int range reports the field and the original overflow") {
    val error = rejected("FarDate.day")(AvroSchema[FarDate])
    error.getCause shouldBe an[ArithmeticException]
  }

  test("omitting only the six unsafe outer defaults preserves 5.3.0 wire bytes in both directions") {
    val schema = new Schema.Parser().parse(AvroSchema[Required].toString)
    schema.getFields.forEach(field => field.hasDefaultValue shouldBe false)
    schema.getField("list").schema().getField("xs").hasDefaultValue shouldBe true
    schema.getField("tone").schema().getField("t").hasDefaultValue shouldBe true
    val writer = Encoder[Required].directWriter(schema)
    val decoder = Decoder[Required].strict
    // Captured with avro4s-core 5.3.0 and the same model without @AvroNoDefault.
    for ((value, hex) <- List(Required(9) -> "1202020402020202027802026e",
                              alternate -> "1200040000000000000000040263")) {
      val bytes = java.util.HexFormat.of().parseHex(hex)
      rawBytes(writer.write(value, _)) shouldBe bytes
      direct(decoder, schema, bytes) shouldBe value
      generic(decoder, schema, bytes) shouldBe value
    }
  }

  private def checkSerialized[T](derived: SchemaFor[T]): Unit = {
    val bytes = serialize(derived)
    val plain = serialize(SchemaFor[T](derived.schema))
    bytes.length should be <= (plain.length + 64)
    restore[T](bytes).schema.toString shouldBe derived.schema.toString
  }

  test("derived record schemas serialize without retaining a field's non-serializable state") {
    checkSerialized(SchemaFor[Container])
  }

  test("derived record unions serialize without retaining their subtype instances") {
    checkSerialized(SchemaFor[Entry])
  }

  test("plain records and record unions serialize at schema size") {
    checkSerialized(SchemaFor[Inner])
    checkSerialized(SchemaFor[Pay])
    checkSerialized(SchemaFor[Required])
  }
}
