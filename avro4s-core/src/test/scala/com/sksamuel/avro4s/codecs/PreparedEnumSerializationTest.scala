package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.enums.EnumCodecTest.Period
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.apache.avro.io.DecoderFactory
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import scala.util.Using

object PreparedEnumSerializationTest {
  def copy[A](value: A): A = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray)))(_.readObject().asInstanceOf[A])
  }

  sealed trait Signal
  case object Stop extends Signal
  case object Go extends Signal
  val schema = AvroSchema[Signal]
  val encoder = Encoder[Signal]
  val decoder = Decoder[Signal]

  object Custom {
    var preparations = 0
    given Decoder[Go.type] = new Decoder[Go.type] {
      def decode(schema: Schema): Any => Go.type = {
        preparations += 1
        _ => Go
      }
    }
    val decoder = Decoder[Signal]
  }
}

class PreparedEnumSerializationTest extends AnyFunSuite with Matchers {
  import PreparedEnumSerializationTest.*
  import DirectDecodeSupport.rawBytes

  test("prepared sealed trait functions survive a copy before and after using their shared symbols") {
    val encode = copy(encoder.encode(schema))
    val decode = copy(decoder.decode(schema))
    decode(encode(Stop)) shouldBe Stop
    copy(decode)(copy(encode)(Go)) shouldBe Go
  }

  test("a direct reader can be copied after reading the first symbol") {
    val reader = decoder.directReader(schema)
    val bytes = rawBytes { out =>
      out.writeEnum(schema.getEnumOrdinal("Stop"))
      out.writeEnum(schema.getEnumOrdinal("Go"))
    }
    val input = DecoderFactory.get().binaryDecoder(bytes, null)
    reader.read(input) shouldBe Stop
    copy(reader).read(input) shouldBe Go
    input.isEnd shouldBe true
  }

  test("a copied reader still prepares a custom subtype only once, on its first symbol") {
    Custom.preparations = 0
    val bytes = rawBytes { out =>
      List("Stop", "Go", "Go").foreach(name => out.writeEnum(schema.getEnumOrdinal(name)))
    }
    val reader = copy(Custom.decoder.directReader(schema))
    val input = DecoderFactory.get().binaryDecoder(bytes, null)
    reader.read(input) shouldBe Stop
    Custom.preparations shouldBe 0
    reader.read(input) shouldBe Go
    reader.read(input) shouldBe Go
    Custom.preparations shouldBe 1
  }

  test("explicit codecs rebuild both tables even when the Scala enum members cannot be serialized") {
    val reversed = SchemaBuilder.enumeration("Period").symbols("Monthly", "Daily")
    for (mapping <- EnumMapping.values) {
      val codec = EnumCodec[Period](mapping)
      val encode = codec.encode(reversed)
      val decode = codec.decode(reversed)
      val expected = if (mapping == EnumMapping.ByName) "Daily" else "Monthly"
      encode(Period.Daily).toString shouldBe expected
      decode(new GenericData.EnumSymbol(reversed, expected)) shouldBe Period.Daily
      copy(encode)(Period.Daily).toString shouldBe expected
      copy(decode)(new GenericData.EnumSymbol(reversed, expected)) shouldBe Period.Daily
      val bytes = rawBytes(copy(codec.directWriter(reversed)).write(Period.Daily, _))
      val input = DecoderFactory.get().binaryDecoder(bytes, null)
      copy(codec.directReader(reversed)).read(input) shouldBe Period.Daily
    }
  }
}

object PreparedEnumSerializationProperties extends Properties("Prepared enum serialization") {
  import PreparedEnumSerializationTest.*
  import DirectDecodeSupport.rawBytes

  private val named = EnumCodec[Signal](EnumMapping.ByName)
  private val legacy = EnumCodec[Signal](EnumMapping.LegacyPositional)
  private val modes = Gen.oneOf((encoder, decoder, false), (named, named, true), (legacy, legacy, false))

  property("serialized functions and direct codecs keep the original mapping for every ordinal") =
    forAll(modes, Gen.oneOf(true, false), Gen.nonEmptyListOf(Gen.oneOf(Stop, Go))) {
      case ((enc, dec, useNames), reverse, values) =>
        val symbols = schema.getEnumSymbols
        val target = if (reverse) SchemaBuilder.enumeration("Signal").symbols(symbols.get(1), symbols.get(0)) else schema
        def index(value: Signal) = (if (useNames) target else schema).getEnumOrdinal(value.toString)
        val encode = copy(enc.encode(target))
        val decode = copy(dec.decode(target))
        val writer = copy(enc.directWriter(target))
        val reader = copy(dec.directReader(target))
        val bytes = rawBytes(out => values.foreach(value => writer.write(value, out)))
        val expected = rawBytes(out => values.foreach(value => out.writeEnum(index(value))))
        val input = DecoderFactory.get().binaryDecoder(expected, null)
        bytes.sameElements(expected) && values.forall { value =>
          val symbol = new GenericData.EnumSymbol(target, target.getEnumSymbols.get(index(value)))
          encode(value) == symbol && decode(symbol) == value && reader.read(input) == value
        } && input.isEnd
    }
}
