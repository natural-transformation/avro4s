package com.sksamuel.avro4s.kafka

import com.sksamuel.avro4s.*
import org.apache.avro.{LogicalTypes, Schema}
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.util.Using

case class DecimalMessage(id: Int, amount: Option[BigDecimal] = Some(BigDecimal("1.28")))

private object DecimalWireFixtures {
  // Produced by WriteReleased.scala.txt with the published 5.3.0 jars.
  def fixture(file: String): Array[Byte] =
    Using.resource(getClass.getResourceAsStream(s"/decimal-defaults/5.3.0/$file"))(_.readAllBytes())

  private val fixed = LogicalTypes.decimal(8, 2).addToSchema(Schema.createFixed("Amount", null, "prices", 4))
  val layouts = List(
    "bytes" -> SchemaFor[BigDecimal],
    "fixed" -> SchemaFor[BigDecimal](fixed),
    "string" -> BigDecimals.AsString
  )
  val encoder = Encoder[DecimalMessage]
  given Decoder[DecimalMessage] = Decoder.derived[DecimalMessage]

  def write(schema: Schema, rows: List[DecimalMessage]): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.binary(schema, encoder).to(out).build())(_.write(rows))
    out.toByteArray
  }

  // Raw binary callers have no embedded writer schema and use their own schema for both.
  def read(schema: Schema, bytes: Array[Byte]): List[DecimalMessage] =
    Using.resource(AvroInputStream.binary[DecimalMessage].from(bytes).build(schema, schema))(_.iterator.toList)
}

class DecimalWireCompatibilityTest extends AnyFunSuite with Matchers {
  import DecimalWireFixtures.{given, *}

  for ((storage, decimal) <- layouts) {
    given SchemaFor[BigDecimal] = decimal
    given SchemaFor[DecimalMessage] = SchemaFor.derived[DecimalMessage]
    val schema = AvroSchema[DecimalMessage]
    val some = DecimalMessage(1)
    val none = DecimalMessage(1, None)

    for ((label, value) <- List("some" -> some, "none" -> none)) {
      val released = fixture(s"$storage-$label.bin")

      test(s"$storage $label from 5.3.0 decodes with the default Kafka serde") {
        val serde = new GenericSerde[DecimalMessage]()
        try serde.deserialize("prices", released) shouldBe value finally serde.close()
      }

      test(s"$storage $label writes exactly the 5.3.0 bytes in Kafka and binary streams") {
        val serde = new GenericSerde[DecimalMessage]()
        try serde.serialize("prices", value) shouldBe released finally serde.close()
        write(schema, List(value)) shouldBe released
      }
    }

    test(s"$storage consumes the entire decimal payload and leaves the next 5.3.0 record intact") {
      val a = fixture(s"$storage-some.bin")
      val b = fixture(s"$storage-none.bin")
      read(schema, a ++ b ++ a) shouldBe List(some, none, some)
    }
  }
}

object DecimalWireProperties extends Properties("Optional decimal wire compatibility") {
  import DecimalWireFixtures.{given, *}

  private val cents = Gen.frequency(
    3 -> Gen.choose(-99999999, 99999999),
    1 -> Gen.oneOf(-99999999, -129, -128, -1, 0, 1, 127, 128, 99999999))

  for ((storage, decimal) <- layouts) {
    given SchemaFor[BigDecimal] = decimal
    val current = AvroSchema[DecimalMessage]
    val released = new Schema.Parser().parse(new java.io.ByteArrayInputStream(fixture(s"$storage.avsc")))

    property(s"$storage preserves both tags and record boundaries in both upgrade directions") =
      forAll(cents, Gen.choose(Int.MinValue, Int.MaxValue)) { (n, id) =>
        val amount = BigDecimal(n, 2)
        val rows = List(DecimalMessage(id, Some(amount)), DecimalMessage(~id, None), DecimalMessage(id, Some(-amount)))
        val oldBytes = write(released, rows)
        val newBytes = write(current, rows)
        newBytes.sameElements(oldBytes) && read(current, oldBytes) == rows && read(released, newBytes) == rows
      }
  }
}
