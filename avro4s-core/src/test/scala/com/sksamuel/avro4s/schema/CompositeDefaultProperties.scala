package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes}
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericDatumReader}
import org.apache.avro.io.DecoderFactory
import org.scalacheck.{Arbitrary, Gen, Properties}
import org.scalacheck.Prop.forAll

import java.time.LocalDate
import scala.util.Try

object CompositeDefaultProperties extends Properties("Composite defaults") {
  import CompositeDefaultTest.{Basket, Choice, Item}

  private val writer = SchemaBuilder.record("Old").fields().requiredInt("id").endRecord()

  sealed trait Payment
  case class Card(amount: BigDecimal) extends Payment
  case class Cash(count: Int) extends Payment
  private val card = AvroSchema[Card]
  private val payment = AvroSchema[Payment]

  // Vary the actual default, not just the old record. Avro parses the JSON schema
  // and supplies the missing field before the Scala decoder sees the value.
  private def resolve[T: Decoder](value: T, schema: Schema): T = {
    val evolved = Schema.createRecord("Old", null, null, false)
    evolved.setFields(java.util.List.of(
      new Schema.Field("id", Schema.create(Schema.Type.INT)),
      new Schema.Field("added", schema, null, DefaultResolver(value, schema))))
    val reader = new Schema.Parser().parse(evolved.toString)
    val in = DecoderFactory.get().binaryDecoder(Array[Byte](2), null)
    val row = new GenericDatumReader[GenericData.Record](writer, reader, new GenericData()).read(null, in)
    require(row.get("id") == Int.box(1) && in.isEnd)
    Decoder[T].decode(reader.getField("added").schema())(row.get("added"))
  }

  private val text = Gen.oneOf(Gen.alphaNumStr, Gen.oneOf("", "quote\"\\", "€", "日", "\n"))
  private val day = Arbitrary.arbitrary[Int].map(n => LocalDate.ofEpochDay(n.toLong))
  private val entry = for {
    name <- text
    number <- Arbitrary.arbitrary[Short]
    date <- Gen.option(day)
  } yield Item(name, number, date)
  private val items = Gen.choose(0, 5).flatMap(n => Gen.listOfN(n, entry))
  private val basketSchema = AvroSchema[Basket]
  private given Decoder[Item] = Decoder.derived[Item]
  private given Decoder[Basket] = Decoder.derived[Basket]

  property("signed narrow values and dates are valid Avro int defaults") =
    forAll(Arbitrary.arbitrary[Byte], Arbitrary.arbitrary[Short], day) { (b, s, date) =>
      resolve(b, AvroSchema[Byte]) == b && resolve(s, AvroSchema[Short]) == s &&
        resolve(date, AvroSchema[LocalDate]) == date
    }

  property("records retain nested dates, options, map keys and collection order through schema JSON") =
    forAll(items, Arbitrary.arbitrary[Int]) { (values, id) =>
      val byName = values.map(v => v.name -> v).toMap
      val basket = Basket(id, values, byName, List(values.map(_.n), Nil))
      resolve(basket, basketSchema) == basket
    }

  // The field's decimal storage is selected by the decimal codec. Wrapping it
  // in a product or union must preserve exactly the same resolved default.
  property("decimal defaults inside a record and a sealed branch agree with a standalone field") =
    forAll(Gen.choose(-99999999L, 99999999L)) { cents =>
      val value = BigDecimal(cents, 2)
      val standalone = resolve(value, card.getField("amount").schema())
      resolve(Card(value), card) == Card(standalone) &&
        resolve[Payment](Card(value), payment) == Card(standalone)
    }

  private val bytes = AvroSchema[List[Byte]]
  private val shorts = AvroSchema[Array[Short]]
  private val dates = AvroSchema[Option[Map[String, LocalDate]]]

  property("byte sequences keep all octets while arrays of narrow integers retain their elements") =
    forAll { (octets: List[Byte], numbers: List[Short]) =>
      resolve(octets, bytes) == octets &&
        resolve(octets.toArray, bytes).sameElements(octets) &&
        resolve(numbers.toArray, shorts).sameElements(numbers)
    }

  property("optional maps distinguish absence from empty and nonempty maps of epoch days") =
    forAll(Gen.option(Gen.mapOf(Gen.zip(text, day)))) { values =>
      resolve(values, dates) == values
    }

  property("dates beyond the signed Avro int range fail instead of wrapping to another day") =
    forAll(Gen.choose(1L, 1000000000L)) { distance =>
      List(Int.MinValue.toLong - distance, Int.MaxValue.toLong + distance).forall { day =>
        Try(DefaultResolver(LocalDate.ofEpochDay(day), AvroSchema[LocalDate]))
          .failed.toOption.exists(_.isInstanceOf[ArithmeticException])
      }
    }

  private val choiceSchema = new Schema.Parser().parse(AvroSchema[Choice].toString)
  private val choiceEncoder = Encoder[Choice].directWriter(choiceSchema)
  private val choiceDecoder = Decoder[Choice]
  private val either = AvroSchema[Either[String, Int]]

  property("Left and Right defaults leave the declared union tags unchanged for subsequent writes") =
    forAll(text, Arbitrary.arbitrary[Int], Arbitrary.arbitrary[Boolean]) { (s, n, flip) =>
      val left: Either[String, Int] = Left(s)
      val right: Either[String, Int] = Right(n)
      val value = if (flip) Choice(n, right, left) else Choice(n, left, right)
      val expected = rawBytes { out =>
        out.writeInt(n)
        List(value.text, value.count).foreach {
          case Left(str) => out.writeIndex(0); out.writeString(str)
          case Right(i) => out.writeIndex(1); out.writeInt(i)
        }
      }
      resolve(left, either) == left && resolve(right, either) == right &&
        rawBytes(choiceEncoder.write(value, _)).sameElements(expected) &&
        generic(choiceDecoder, choiceSchema, expected) == value &&
        direct(choiceDecoder, choiceSchema, expected) == value
    }
}
