package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import scala.jdk.CollectionConverters.*

object EitherJavaEnumTest {
  enum Speed { case Fast, Slow; @AvroName("default") case Normal }
  enum OtherSpeed { case Fast, Slow; @AvroName("default") case Normal }
  given Codec[Speed] = EnumCodec(EnumMapping.ByName)
  given Codec[OtherSpeed] = EnumCodec(EnumMapping.ByName)
}

class EitherJavaEnumTest extends AnyFunSuite with Matchers {
  import EitherJavaEnumTest.*

  test("legacy Java enum data selects its declared schema and decodes by symbol name") {
    val schema = Schema.createUnion(Schema.create(Schema.Type.STRING), Pace.SCHEMA$)
    val decode = Decoder[Either[String, Speed]].decode(schema)
    for ((name, value) <- List("Fast" -> Speed.Fast, "Slow" -> Speed.Slow, "default$" -> Speed.Normal)) {
      decode(OldPace.valueOf(name)) shouldBe Right(value)
      decode(Pace.valueOf(name)) shouldBe Right(value)
    }
    decode("text") shouldBe Left("text")
  }

  test("overlapping enum symbols never make a legacy right enum select Left") {
    val other = Schema.createEnum("OtherPace", null, Pace.SCHEMA$.getNamespace, Pace.SCHEMA$.getEnumSymbols)
    val schema = Schema.createUnion(other, Pace.SCHEMA$)
    val decode = Decoder[Either[OtherSpeed, Speed]].decode(schema)
    decode(OldPace.Fast) shouldBe Right(Speed.Fast)
    decode(new GenericData.EnumSymbol(other, "Fast")) shouldBe Left(OtherSpeed.Fast)
    val reversed = Decoder[Either[Speed, OtherSpeed]].decode(Schema.createUnion(Pace.SCHEMA$, other))
    reversed(OldPace.Slow) shouldBe Left(Speed.Slow)
  }

  test("plain Java enums without an Avro schema are not guessed into a branch") {
    val schema = Schema.createUnion(Schema.create(Schema.Type.STRING), Pace.SCHEMA$)
    val decode = Decoder[Either[String, Speed]].decode(schema)
    intercept[Avro4sDecodingException](decode(java.time.DayOfWeek.MONDAY))
    TypeGuardedDecoding[Speed].guard(Pace.SCHEMA$).isDefinedAt(java.time.DayOfWeek.MONDAY) shouldBe false
  }
}
