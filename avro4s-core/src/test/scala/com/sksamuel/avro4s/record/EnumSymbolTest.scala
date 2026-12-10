package com.sksamuel.avro4s.record

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumWriter, GenericRecord}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}

object EnumSymbolTest {

  sealed trait Size
  case object Small extends Size
  case object Large extends Size

  case class Shirt(size: Size)
  case class DefaultShirt(size: Size = Small)
  case class Shirts(first: Option[Size], others: List[Size], named: Map[String, Size])

  @AvroName("Temperature")
  sealed trait Heat
  @AvroName("warm") case object Hot extends Heat
  @AvroName("cool") @AvroSortPriority(5) case object Cold extends Heat

  @AvroName("Direction") @AvroAlias("Course")
  enum Way { case Up, Down }

  // Renamed case objects.
  sealed trait Status
  case object Pending extends Status
  @AvroAlias("Canceled") case object Cancelled extends Status
  enum Level {
    case Low
    @AvroAlias("Top") case High
  }

  // Two case objects with one name. Their schema cannot be derived, so it is written by hand.
  sealed trait Twin
  object First { case object Same extends Twin }
  object Second { case object Same extends Twin }

  val sizeEncoder: Encoder[Size] = Encoder[Size]
  val sizeDecoder: Decoder[Size] = Decoder[Size]
}

/** Which symbol of an enum stands for which case object, when a schema is not the derived one. */
class EnumSymbolTest extends AnyFunSuite with Matchers {
  import EnumSymbolTest.*

  private def enumOf(symbols: String*): Schema =
    SchemaBuilder.enumeration("Size").namespace(AvroSchema[Size].getNamespace).symbols(symbols*)

  private def symbol(schema: Schema, name: String) = new GenericData.EnumSymbol(schema, name)

  private def recordSchema(name: String, size: Schema): Schema =
    SchemaBuilder.record(name).namespace(AvroSchema[Size].getNamespace).fields().name("size").`type`(size).noDefault().endRecord()

  /** A data file that another program wrote, with its own order of the symbols. */
  private def file(name: String, size: Schema, symbols: String*): Array[Byte] = {
    val schema = recordSchema(name, size)
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[GenericRecord](new GenericDatumWriter[GenericRecord](schema))
    writer.create(schema, out)
    symbols.foreach { name =>
      val record = new GenericData.Record(schema)
      record.put("size", symbol(size, name))
      writer.append(record)
    }
    writer.close()
    out.toByteArray
  }

  // ---- reading ----

  test("a data file without a reader schema, whatever the order of its symbols") {
    for (symbols <- Seq(Seq("Small", "Large"), Seq("Large", "Small"), Seq("Medium", "Small", "Large"), Seq("Large", "Medium", "Small")))
      withClue(s"$symbols: ") {
        AvroInputStream.data[Shirt].from(file("Shirt", enumOf(symbols*), "Large", "Small")).build.iterator.toList shouldBe
          List(Shirt(Large), Shirt(Small))
      }
  }

  test("a data file with fewer symbols than there are case objects") {
    AvroInputStream.data[Shirt].from(file("Shirt", enumOf("Large"), "Large")).build.iterator.toList shouldBe List(Shirt(Large))
  }

  test("enums in options, lists and maps") {
    val size = enumOf("Large", "Small")
    val schema = SchemaBuilder.record("Shirts").fields()
      .name("first").`type`(Schema.createUnion(Schema.create(Schema.Type.NULL), size)).noDefault()
      .name("others").`type`(Schema.createArray(size)).noDefault()
      .name("named").`type`(Schema.createMap(size)).noDefault().endRecord()
    val record = new GenericData.Record(schema)
    record.put("first", symbol(size, "Small"))
    record.put("others", java.util.List.of(symbol(size, "Large"), symbol(size, "Small")))
    record.put("named", java.util.Map.of("a", symbol(size, "Large")))
    Decoder[Shirts].decode(schema)(record) shouldBe Shirts(Some(Small), List(Large, Small), Map("a" -> Large))
  }

  test("a symbol without a case object is an error that names it") {
    val schema = enumOf("Small", "Medium", "Large")
    val error = intercept[Avro4sDecodingException](sizeDecoder.decode(schema)(symbol(schema, "Medium")))
    error.getMessage should include("Medium")
    sizeDecoder.decode(schema)(symbol(schema, "Large")) shouldBe Large
  }

  test("a symbol without a case object takes the default of the field") {
    val bytes = file("DefaultShirt", enumOf("Large", "Medium"), "Medium", "Large")
    AvroInputStream.data[DefaultShirt].from(bytes).build.iterator.toList shouldBe List(DefaultShirt(Small), DefaultShirt(Large))
  }

  test("a decoder prepared with one schema reads a symbol that only another schema has") {
    val older = enumOf("Small")
    val newer = enumOf("Large", "Small")
    val decode = sizeDecoder.decode(older)
    decode(symbol(newer, "Large")) shouldBe Large
    decode(symbol(newer, "Small")) shouldBe Small
  }

  // ---- writing ----

  test("an encoder writes the symbol of the case object, whatever the order in the schema") {
    for (symbols <- Seq(Seq("Small", "Large"), Seq("Large", "Small"), Seq("Medium", "Large", "Small"))) withClue(s"$symbols: ") {
      val schema = enumOf(symbols*)
      val encode = sizeEncoder.encode(schema)
      val decode = sizeDecoder.decode(schema)
      for (size <- Seq[Size](Small, Large)) {
        encode(size) shouldBe symbol(schema, size.toString)
        decode(encode(size)) shouldBe size
      }
    }
  }

  test("a case object without a symbol in the schema is an error that names it") {
    val schema = enumOf("Large")
    val encode = sizeEncoder.encode(schema)
    encode(Large) shouldBe symbol(schema, "Large")
    intercept[Avro4sEncodingException](encode(Small)).getMessage should include("Small")
  }

  // ---- names ----

  test("the names and the order that annotations give") {
    val derived = AvroSchema[Heat]
    derived.getEnumSymbols shouldBe java.util.List.of("cool", "warm")
    val reordered = SchemaBuilder.enumeration("Temperature").symbols("warm", "cool")
    for (schema <- Seq(derived, reordered)) {
      Encoder[Heat].encode(schema)(Hot) shouldBe symbol(schema, "warm")
      Encoder[Heat].encode(schema)(Cold) shouldBe symbol(schema, "cool")
      Decoder[Heat].decode(schema)(symbol(schema, "warm")) shouldBe Hot
      Decoder[Heat].decode(schema)(symbol(schema, "cool")) shouldBe Cold
    }
  }

  test("a scala 3 enum") {
    val derived = AvroSchema[Way]
    derived.getEnumSymbols shouldBe java.util.List.of("Up", "Down")
    val reordered = SchemaBuilder.enumeration("Direction").symbols("Down", "Up")
    for (schema <- Seq(derived, reordered)) {
      Encoder[Way].encode(schema)(Way.Up) shouldBe symbol(schema, "Up")
      Decoder[Way].decode(schema)(symbol(schema, "Up")) shouldBe Way.Up
      Decoder[Way].decode(schema)(symbol(schema, "Down")) shouldBe Way.Down
    }
  }

  test("a renamed case object, with an alias for its old name") {
    for (symbols <- Seq(Seq("Pending", "Canceled"), Seq("Canceled", "Pending"), Seq("Canceled"))) withClue(s"$symbols: ") {
      val schema = SchemaBuilder.enumeration("Status").symbols(symbols*)
      Decoder[Status].decode(schema)(symbol(schema, "Canceled")) shouldBe Cancelled
      Encoder[Status].encode(schema)(Cancelled) shouldBe symbol(schema, "Canceled")
    }
    // The name wins over the alias.
    val both = SchemaBuilder.enumeration("Status").symbols("Canceled", "Cancelled", "Pending")
    Encoder[Status].encode(both)(Cancelled) shouldBe symbol(both, "Cancelled")
    Decoder[Status].decode(both)(symbol(both, "Canceled")) shouldBe Cancelled
  }

  test("a renamed case of a scala 3 enum, with an alias for its old name") {
    val schema = SchemaBuilder.enumeration("Level").symbols("Top", "Low")
    Decoder[Level].decode(schema)(symbol(schema, "Top")) shouldBe Level.High
    Decoder[Level].decode(schema)(symbol(schema, "Low")) shouldBe Level.Low
    Encoder[Level].encode(schema)(Level.High) shouldBe symbol(schema, "Top")
  }

  test("an alias of a scala 3 enum is not an alias of its cases") {
    val schema = SchemaBuilder.enumeration("Direction").symbols("Course", "Up", "Down")
    intercept[Avro4sDecodingException](Decoder[Way].decode(schema)(symbol(schema, "Course")))
    Encoder[Way].encode(schema)(Way.Down) shouldBe symbol(schema, "Down")
  }

  test("a schema with other names, and too few of them, fits no case object") {
    val schema = enumOf("LARGE")
    intercept[Avro4sConfigurationException](sizeDecoder.decode(schema))
    intercept[Avro4sConfigurationException](sizeEncoder.encode(schema))
  }

  test("a schema with other names for all symbols has them in the order of the derived schema") {
    val schema = enumOf("SMALL", "LARGE")
    sizeEncoder.encode(schema)(Small) shouldBe symbol(schema, "SMALL")
    sizeEncoder.encode(schema)(Large) shouldBe symbol(schema, "LARGE")
    sizeDecoder.decode(schema)(symbol(schema, "SMALL")) shouldBe Small
    sizeDecoder.decode(schema)(symbol(schema, "LARGE")) shouldBe Large
  }

  test("case objects with the same name have the order of the schema") {
    val schema = SchemaBuilder.enumeration("Twin").symbols("Same", "Other")
    val decode = Decoder[Twin].decode(schema)
    val encode = Encoder[Twin].encode(schema)
    Set(decode(symbol(schema, "Same")), decode(symbol(schema, "Other"))) shouldBe Set(First.Same, Second.Same)
    for (twin <- Seq[Twin](First.Same, Second.Same)) decode(encode(twin)) shouldBe twin
  }

  test("the function of an enum decoder round trips through Java serialization") {
    val schema = enumOf("Large", "Small")
    val out = new ByteArrayOutputStream()
    new ObjectOutputStream(out).writeObject(sizeDecoder.decode(schema))
    val decode = new ObjectInputStream(new ByteArrayInputStream(out.toByteArray)).readObject().asInstanceOf[Any => Size]
    decode(symbol(schema, "Large")).toString shouldBe "Large"
  }
}
