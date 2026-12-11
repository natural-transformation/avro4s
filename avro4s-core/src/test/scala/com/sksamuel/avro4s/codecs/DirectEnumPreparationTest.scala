package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.apache.avro.io.DecoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object DirectEnumPreparationTest {
  sealed trait Gear
  case object Low extends Gear
  case object High extends Gear

  // The derived decoder of the enum uses it. An enum codec takes the cases as they are.
  var prepared = 0
  given Decoder[High.type] = new Decoder[High.type] {
    override def decode(schema: Schema): Any => High.type = { prepared += 1; _ => High }
  }
  val gear: Codec[Gear] = EnumCodec(EnumMapping.ByName)

  enum Pace { case Slow; @AvroAlias("Quick") case Fast }
  object Pace {
    given Codec[Pace] = EnumCodec(EnumMapping.ByName)
  }
  case class Walk(pace: Pace = Pace.Slow)
}

/** An enum codec on the direct path. */
class DirectEnumPreparationTest extends AnyFunSuite with Matchers {
  import DirectEnumPreparationTest.*
  import DirectDecodeSupport.*

  private val schema = SchemaBuilder.enumeration("Gear").symbols("High", "Low")

  test("an enum codec does not use the decoders of its cases, on either path") {
    prepared = 0
    val decode = gear.decode(schema)
    Seq("High", "Low").map(symbol => decode(new GenericData.EnumSymbol(schema, symbol))) shouldBe Seq(High, Low)
    val in = DecoderFactory.get().binaryDecoder(Array[Byte](2, 0, 0), null)
    val reader = gear.directReader(schema)
    List.fill(3)(reader.read(in)) shouldBe List(Low, High, High)
    prepared shouldBe 0
  }

  test("a schema that has only an alias of a case fits, so an unknown symbol is the default of its field") {
    val pace = SchemaBuilder.enumeration("Pace").symbols("Quick", "Warp")
    val walk = SchemaBuilder.record("Walk").fields().name("pace").`type`(pace).noDefault().endRecord()
    for ((symbol, expected) <- Seq("Quick" -> Pace.Fast, "Warp" -> Pace.Slow)) {
      val bytes = binaryOf(walk, recordOf(walk, "pace" -> new GenericData.EnumSymbol(pace, symbol)))
      generic(Decoder[Walk], walk, bytes) shouldBe Walk(expected)
      direct(Decoder[Walk], walk, bytes) shouldBe Walk(expected)
    }
  }
}
