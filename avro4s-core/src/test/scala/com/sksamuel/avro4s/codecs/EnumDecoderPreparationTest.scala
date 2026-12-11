package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.avro.io.DecoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object EnumDecoderPreparationTest {
  sealed trait Mode
  case object On extends Mode
  case object Off extends Mode
  case object Auto extends Mode

  case class Switch(id: Int, mode: Mode)

  /** An enum with one case object that cannot be initialised. */
  sealed trait Region
  case object North extends Region
  case object Broken extends Region {
    val setting: String = throw new IllegalStateException("cannot be initialised")
  }
  case class Parcel(id: Int, region: Region)
}

/**
  * A sealed trait enum prepares the decoder of a subtype when it decodes the first value of
  * that subtype. So a subtype that fails, with any throwable, fails only for its own symbol.
  */
class EnumDecoderPreparationTest extends AnyFunSuite with Matchers {
  import EnumDecoderPreparationTest.*
  import DirectDecodeSupport.recordOf

  private def symbol(schema: Schema, name: String) = new GenericData.EnumSymbol(schema, name)

  /** Some of these throwables would stop the whole test run, so they become test failures here. */
  private def prepared[A](preparation: => A): A =
    try preparation catch { case t: Throwable => fail(s"preparation threw $t") }

  private def failing(throwable: => Throwable): Decoder[Auto.type] = new Decoder[Auto.type] {
    def decode(schema: Schema): Any => Auto.type = throw throwable
  }

  test("a subtype decoder that cannot be prepared fails only for its own symbol, with any throwable") {
    val schema = AvroSchema[Mode]
    val throwables = List(new IllegalStateException("x"), new AssertionError("x"), new NoClassDefFoundError("x"),
      new ExceptionInInitializerError("x"), new StackOverflowError("x"), new InterruptedException("x"))
    for (throwable <- throwables) {
      given Decoder[Auto.type] = failing(throwable)
      val decode = prepared(Decoder[Mode].decode(schema))
      decode(symbol(schema, "Off")) shouldBe Off
      // Twice: a failed preparation is not kept.
      for (_ <- 1 to 2) intercept[Throwable](decode(symbol(schema, "Auto"))) should be theSameInstanceAs throwable
      decode(symbol(schema, "On")) shouldBe On
    }
  }

  test("a record with such an enum field can be prepared, on both paths") {
    given Decoder[Auto.type] = failing(new NoClassDefFoundError("x"))
    val decoder = Decoder[Switch]
    val schema = AvroSchema[Switch]
    val decode = prepared(decoder.decode(schema))
    decode(recordOf(schema, "id" -> 7, "mode" -> symbol(schema.getField("mode").schema(), "On"))) shouldBe Switch(7, On)

    val reader = prepared(decoder.directReader(schema))
    val index = schema.getField("mode").schema().getEnumOrdinal("On")
    val bytes = DirectDecodeSupport.rawBytes { e => e.writeInt(7); e.writeEnum(index) }
    reader.read(DecoderFactory.get().binaryDecoder(bytes, null)) shouldBe Switch(7, On)
  }

  test("a case object that cannot be initialised fails only for its own symbol") {
    val schema = AvroSchema[Parcel]
    val regions = schema.getField("region").schema()
    val decode = prepared(Decoder[Parcel].decode(schema))
    decode(recordOf(schema, "id" -> 1, "region" -> symbol(regions, "North"))) shouldBe Parcel(1, North)
    for (_ <- 1 to 2)
      intercept[LinkageError](decode(recordOf(schema, "id" -> 2, "region" -> symbol(regions, "Broken"))))
    decode(recordOf(schema, "id" -> 3, "region" -> symbol(regions, "North"))) shouldBe Parcel(3, North)
  }
}
