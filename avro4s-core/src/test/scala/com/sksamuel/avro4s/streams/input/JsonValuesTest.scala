package com.sksamuel.avro4s.streams.input

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream

object JsonValuesTest {
  case class Page(n: Int)
  case class Novel(@AvroAlias("first") page: Page)
  case class Shelf(id: Int, novels: Map[String, Novel])
  case class Street(name: String)
  case class House(id: Int, street: Street, others: List[Street], byName: Map[String, Street], name: String)
}

/** The values that a JSON stream takes from its input: without other fields, and otherwise unchanged. */
class JsonValuesTest extends AnyFunSuite with Matchers {
  import JsonInputStreamTest.*
  import JsonValuesTest.*

  private def read[T: Decoder](json: String, schema: Schema): List[Option[T]] =
    AvroInputStream.json[T].from(json.getBytes("UTF-8")).build(schema, schema).tryIterator.take(10).map(_.toOption).toList

  private def readings(json: String, schema: Schema = readingSchema): List[Option[Reading]] = read(json, schema)(using readingDecoder)

  test("a field that the writer schema does not have is ignored") {
    val unknown = Seq("1", "\"x\"", "null", "[1,{\"y\":[]}]", "{}", "{\"y\":{\"text\":\"z\"}}")
    val jobDecoder = Decoder[Job]
    val jobSchema = AvroSchema[Job]
    val stateDecoder = Decoder[State]
    val stateSchema = AvroSchema[State]
    val namespace = jobSchema.getNamespace
    for (value <- unknown) withClue(s"$value: ") {
      val x = s""""x":$value"""
      readings(s"""{$x,"text":"a"}{"text":"b",$x}{"text":"c"}""") shouldBe
        List("a", "b", "c").map(text => Some(Reading(text)))
      // A record that has no values of its own, only those of another record.
      read(s"""{$x,"inner":{"text":"a"}}{"inner":{"text":"b"},$x}""", outerSchema)(using outerDecoder) shouldBe
        List("a", "b").map(text => Some(Outer(Reading(text))))
      // A record that ends with a record without values.
      val done = s"""{"$namespace.Done":{}}"""
      read(s"""{$x,"id":1,"state":$done}{"id":2,"state":$done,$x}{"id":3,"state":$done}""", jobSchema)(using jobDecoder) shouldBe
        List(1, 2, 3).map(id => Some(Job(id, Done)))
      // A union of records.
      read(s"""{"$namespace.Failed":{$x,"reason":"a"}}$done""", stateSchema)(using stateDecoder) shouldBe List(Some(Failed("a")), Some(Done))
    }
  }

  test("an unknown field is ignored at any depth") {
    val decoder = Decoder[House]
    val schema = AvroSchema[House]
    val house = House(1, Street("a"), List(Street("b"), Street("c")), Map("k" -> Street("d")), "e")
    // Avro's decoder would go on after the first } in such a field, and take the name there for the name of the house.
    for (x <- Seq("", ""","x":{"y":{},"name":"wrong"}""", ""","x":[{},{"name":"wrong"}]""", ""","x":1"""))
      withClue(s"$x: ") {
        val json = s"""{"id":1,"street":{"name":"a"$x},"others":[{"name":"b"$x},{"name":"c"$x}],"byName":{"k":{"name":"d"$x}},"name":"e"$x}"""
        read(json + json, schema)(using decoder) shouldBe List(Some(house), Some(house))
      }
  }

  test("a field by an alias of the writer schema") {
    val writer = new Schema.Parser().parse(
      s"""{"type":"record","name":"Reading","namespace":"${readingSchema.getNamespace}","fields":[{"name":"text","type":"string","aliases":["old"]}]}""")
    readings("""{"old":"a"}{"text":"b"}{"older":"c"}""", writer) shouldBe List(Some(Reading("a")), Some(Reading("b")), None)
  }

  test("a field that is there twice, also once by its name and once by its alias") {
    val decoder = Decoder[Shelf]
    val schema = AvroSchema[Shelf]
    val shelf = Shelf(5, Map("a" -> Novel(Page(1)), "b" -> Novel(Page(2))))
    val b = """"b":{"page":{"n":2}}"""
    for (a <- Seq(""""page":{"n":1}""", """"page":{"n":1},"page":{"n":3}""", """"page":{"n":1},"first":{"n":3}""", """"first":{"n":1},"page":{"n":3}"""))
      withClue(s"$a: ") {
        read(s"""{"id":5,"novels":{"a":{$a},$b}} {"novels":{"a":{$a},$b},"id":5,"id":6}""", schema)(using decoder) shouldBe List(Some(shelf), Some(shelf))
      }
  }

  test("an unknown field that holds records is not read as the next record") {
    val others = """"others":[{"text":"x"},{"text":"y"}]"""
    val json = s"""{"text":"a",$others} {"text":"b"} {"text":"c","other":{"others":[{$others}]}} {$others,"text":"d"}"""
    readings(json) shouldBe List("a", "b", "c", "d").map(text => Some(Reading(text)))
  }

  test("a number stays the number that was written") {
    val double = Schema.create(Schema.Type.DOUBLE)
    val string = Schema.create(Schema.Type.STRING)
    // equals tells -0.0 from 0.0
    read[Double]("-0.0", double).head.get.equals(-0.0) shouldBe true
    read[Double]("""1e1000 -1e1000 "Infinity" 1.5 4.9E-324 12345678901234567890123""", double) shouldBe
      List(Double.PositiveInfinity, Double.NegativeInfinity, Double.PositiveInfinity, 1.5, Double.MinPositiveValue, 12345678901234567890123.0).map(Some(_))
    read[Double](""" "NaN" """, double).head.get.isNaN shouldBe true
    // A number is no string, not even one that is too large for a double.
    read[String]("""1e1000 "ok" "1e1000" "Infinity" 7""", string) shouldBe List(None, Some("ok"), Some("1e1000"), Some("Infinity"), None)
    read[Map[String, String]]("""{"a":1e1000} {"a":"Infinity"}""", Schema.createMap(string)) shouldBe List(None, Some(Map("a" -> "Infinity")))
  }

  test("strings of all kinds") {
    val texts = List("", "plain", "é", "漢字", "😀", "a\"b\\c\n", "\u0000")
    val written = new ByteArrayOutputStream()
    val writer = AvroOutputStream.json[Reading].to(written).build()
    texts.foreach(text => writer.write(Reading(text)))
    writer.close()
    readings(written.toString("UTF-8")) shouldBe texts.map(text => Some(Reading(text)))
    val utf16 = new String(written.toByteArray, "UTF-8").getBytes("UTF-16")
    AvroInputStream.json[Reading](using readingDecoder).from(utf16).build(readingSchema, readingSchema).iterator.toList shouldBe texts.map(Reading(_))
    // Half of a surrogate pair is no text, but Avro reads it.
    readings("""{"text":"\ud83d"}{"text":"b"}""").map(_.map(_.text.length)) shouldBe List(Some(1), Some(1))
  }
}
