package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes}
import com.sksamuel.avro4s.enums.DerivedEnumSafetyTest.{Shade, Shape, State}
import org.apache.avro.{AvroTypeException, Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericDatumReader}
import org.apache.avro.io.DecoderFactory
import org.scalacheck.{Arbitrary, Gen, Properties}
import org.scalacheck.Prop.forAll

import java.time.LocalDate
import scala.util.Try

object CompositeDefaultProperties extends Properties("Composite defaults") {
  import CompositeDefaultTest.{Basket, Choice, Item, Label, Optional, Painted, given}

  private val writer = SchemaBuilder.record("Old").fields().requiredInt("id").endRecord()

  sealed trait Payment
  case class Card(amount: BigDecimal) extends Payment
  case class Cash(count: Int) extends Payment
  private val card = AvroSchema[Card]
  private val payment = AvroSchema[Payment]

  // Vary the actual default, not just the old record. Avro parses the JSON schema
  // and supplies the missing field before the Scala decoder sees the value.
  private def resolve[T: Decoder](value: T, schema: Schema): T =
    readDefault[T](DefaultResolver(value, schema), schema)

  private def readDefault[T: Decoder](encoded: AnyRef, schema: Schema): T = {
    val evolved = Schema.createRecord("Old", null, null, false)
    evolved.setFields(java.util.List.of(
      new Schema.Field("id", Schema.create(Schema.Type.INT)),
      new Schema.Field("added", schema, null, encoded)))
    val reader = new Schema.Parser().parse(evolved.toString)
    val in = DecoderFactory.get().binaryDecoder(Array[Byte](2), null)
    val row = new GenericDatumReader[GenericData.Record](writer, reader, new GenericData()).read(null, in)
    require(row.get("id") == Int.box(1) && in.isEnd)
    Decoder[T].strict.decode(reader.getField("added").schema())(row.get("added"))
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

  @AvroName("Wire") case class Named(s: String)
  case class Plain(s: String)
  case class Legacy(named: Option[Named] = Some(Named("ok")), plain: Option[Plain] = Some(Plain("ok")))

  property("renamed and ordinary optional records retain their historical wire indices") = {
    val schema = new Schema.Parser().parse(AvroSchema[Legacy].toString)
    val writer = Encoder[Legacy].directWriter(schema)
    val decoder = Decoder[Legacy].strict
    forAll(Gen.option(text), Gen.option(text)) { (a, b) =>
      val value = Legacy(a.map(Named.apply), b.map(Plain.apply))
      val expected = rawBytes { out =>
        out.writeIndex(if (a.isEmpty) 0 else 1)
        a.foreach(out.writeString)
        out.writeIndex(if (b.isEmpty) 1 else 0)
        b.foreach(out.writeString)
      }
      rawBytes(writer.write(value, _)).sameElements(expected) &&
        generic(decoder, schema, expected) == value && direct(decoder, schema, expected) == value
    }
  }

  property("record union defaults must name the record that Avro will actually select") = {
    val list = SchemaFor[List[Payment]]
    val schema = list.schema
    forAll(Gen.choose(-99999999L, 99999999L)) { cents =>
      val card = Card(BigDecimal(cents, 2))
      val good = list.nestedDefault(List(card), schema)
      readDefault[List[Payment]](good, schema) == List(card) &&
        Try(list.nestedDefault(List(Cash(cents.toInt)), schema)).failed.toOption.exists(_.isInstanceOf[AvroTypeException])
    }
  }

  property("nested None and empty collections must stay distinguishable") = {
    val lists = SchemaFor[Option[List[Int]]]
    val nullFirst = lists.schema
    val arrayFirst = Schema.createUnion(nullFirst.getTypes.get(1), nullFirst.getTypes.get(0))
    forAll { (values: List[Int]) =>
      val present = lists.nestedDefault(Some(values), arrayFirst)
      readDefault[Option[List[Int]]](present, arrayFirst) == Some(values) &&
        readDefault[Option[List[Int]]](lists.nestedDefault(None, nullFirst), nullFirst).isEmpty &&
        Try(lists.nestedDefault(None, arrayFirst)).failed.toOption.exists(_.isInstanceOf[AvroTypeException])
    }
  }

  property("optional Either writes null, Left and Right at their original Avro indices") = {
    val schema = new Schema.Parser().parse(AvroSchema[Optional].toString)
    val writer = Encoder[Optional].directWriter(schema)
    val decoder = Decoder[Optional]
    forAll(text, Arbitrary.arbitrary[Int]) { (s, n) =>
      List(None, Some(Left(s)), Some(Right(n))).forall { note =>
        val row = Optional(n, note)
        val expected = rawBytes { out =>
          out.writeInt(n)
          note match {
            case None => out.writeIndex(0)
            case Some(Left(str)) => out.writeIndex(1); out.writeString(str)
            case Some(Right(i)) => out.writeIndex(2); out.writeInt(i)
          }
        }
        rawBytes(writer.write(row, _)).sameElements(expected) &&
          generic(decoder, schema, expected) == row && direct(decoder, schema, expected) == row
      }
    }
  }

  property("numeric defaults retain the first branch and reject a shadowed Right, even inside a map") = {
    val numeric = AvroSchema[Either[Int, Long]]
    val mapped = AvroSchema[Map[String, Either[Int, Long]]]
    forAll { (n: Int, wide: Long) =>
      val left: Either[Int, Long] = Left(n)
      val right: Either[Int, Long] = Right(wide)
      // Check Avro's behavior independently of DefaultResolver. The second
      // branch's JSON number is read as an int regardless of the Scala type.
      val field = new Schema.Field("n", numeric, null, Long.box(n.toLong))
      val actual = new GenericData().getDefaultValue(field)
      actual.isInstanceOf[java.lang.Integer] && actual == Int.box(n) && resolve(left, numeric) == left &&
        List(Try(DefaultResolver(right, numeric)), Try(DefaultResolver(Map("x" -> right), mapped)))
          .forall(_.failed.toOption.exists(_.isInstanceOf[AvroTypeException]))
    }
  }

  property("bytes and strings share a JSON representation but bytes and arrays remain distinct") = {
    val ambiguous = AvroSchema[Either[String, List[Byte]]]
    val distinct = AvroSchema[Either[List[Byte], List[Int]]]
    forAll { (bytes: List[Byte], ints: List[Int]) =>
      val left = DefaultResolver(Left(bytes), distinct).asInstanceOf[Array[Byte]]
      val right = DefaultResolver(Right(ints), distinct)
      Try(DefaultResolver(Right(bytes), ambiguous)).failed.toOption.exists(_.isInstanceOf[AvroTypeException]) &&
        left.sameElements(bytes) && right == java.util.Arrays.asList(ints*)
    }
  }

  property("nested record, collection and option defaults use derived enum names and omit transient fields") = {
    val derived = SchemaFor[Painted]
    val schema = derived.schema
    val shades = Gen.oneOf(Shade.Dark, Shade.Bright)
    val states = Gen.listOf(Gen.oneOf(State.Empty, State.Ready))
    forAll(Arbitrary.arbitrary[Int], shades, states, Gen.option(shades)) { (id, shade, tags, maybe) =>
      val row = Painted(id, Label(shade), tags, Map("key" -> maybe))
      val encoded = derived.nestedDefault(row.copy(label = Label(shade, "discard")), schema)
      val actual = readDefault[Painted](encoded, schema)
      org.scalacheck.Prop(actual == row) :| s"Decoded $actual from $encoded, expected $row"
    }
  }

  property("a custom converter takes precedence inside a nested collection") = {
    given SchemaFor[String] = SchemaFor[String](Schema.create(Schema.Type.STRING), value => "prefix-" + value)
    val labels = SchemaFor[Map[String, List[String]]]
    val schema = labels.schema
    forAll(Gen.listOf(text)) { strings =>
      val encoded = labels.nestedDefault(Map("entries" -> strings), schema)
      readDefault[Map[String, List[String]]](encoded, schema) == Map("entries" -> strings.map("prefix-" + _))
    }
  }

  property("a nested enum case with fields cannot become a symbol") = {
    val shapes = SchemaFor[Array[Shape]]
    val schema = shapes.schema
    forAll { (radius: Int) =>
      Try(shapes.nestedDefault(Array(Shape.Disc(radius)), schema))
        .failed.toOption.exists(_.isInstanceOf[Avro4sEncodingException])
    }
  }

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
