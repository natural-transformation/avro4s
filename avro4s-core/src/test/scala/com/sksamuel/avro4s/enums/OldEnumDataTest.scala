package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.enums.EnumFixtures.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.jdk.CollectionConverters.*
import scala.util.Try

object OldEnumDataTest {

  // Each case has the name of the other one.
  enum Swapped { @AvroName("Large") case Small; @AvroName("Small") case Large }
  case class Box(size: Swapped)
  object BoxByName {
    given Codec[Swapped] = EnumCodec(EnumMapping.ByName)
    val encoder: Encoder[Box] = Encoder.derived[Box]
    val decoder: Decoder[Box] = Decoder.derived[Box]
  }

  // Enums whose order one cannot conclude from the schema or from the source.
  enum Rank extends java.lang.Enum[Rank] { case Low; @AvroSortPriority(10) case High }
  sealed trait Animal
  object Wild { case object Wolf extends Animal; case object Bear extends Animal }
  sealed trait Pet extends Animal
  object Home { case object Cat extends Pet; case object Dog extends Pet }

  // The sizes of Shirt, as a program of today could have them.
  enum Format { case Big, Normal, Little }
  enum Wide { @AvroAlias("Huge") case Big; case Normal, Little }
  enum Renamed { @AvroAlias("Large") case Big; @AvroAlias("Medium") case Normal; @AvroAlias("Small") case Little }
  // Wrong: with the symbols that the released version wrote as aliases, and not the old names.
  enum Misnamed { @AvroAlias("Medium") case Big; @AvroAlias("Small") case Normal; @AvroAlias("Large") case Little }

  // Its objects are equal to each other.
  sealed trait Same { override def equals(other: Any): Boolean = other.isInstanceOf[Same]; override def hashCode: Int = 0 }
  case object First extends Same
  case object Second extends Same

  // A case that has its old name as an alias.
  enum Kept { @AvroAlias("Earlier") case Now; case Other }

  // A case with the name of its enum, without and with its name in Scala as an alias.
  enum Stage { @AvroName("Stage") case Ready; case Idle }
  enum Phase { @AvroName("Phase") @AvroAlias("Ready") case Ready; case Idle }
  case class Item(id: Int, size: Format = Format.Normal)
}

/** The steps under "Old enum data" in the README. */
class OldEnumDataTest extends AnyFunSuite with Matchers {
  import OldEnumDataTest.*

  /** Step 1: the symbol that a codec writes for each case. */
  private def written[T](encoder: Encoder[T], schema: Schema)(cases: T*): Seq[String] =
    cases.map(value => encoder.encode(schema)(value).toString)

  /** Step 2: what each symbol means that the old program writes. */
  private def meaningOf[T](old: Encoder[T], schema: Schema)(cases: T*): Map[String, T] =
    cases.map(value => old.encode(schema)(value).toString -> value).toMap

  /** Step 2, as in the README: the symbols that the codec by name reads as something else. */
  private def misread[T <: AnyRef](meaning: Map[String, T], schema: Schema)(codec: EnumCodec[T]): Set[String] = {
    val byName = codec.decode(schema)
    meaning.filterNot((symbol, size) => Try(byName(new GenericData.EnumSymbol(schema, symbol))).toOption.exists(_ eq size)).keySet
  }

  /** Step 3: the decoder that knows what the symbols mean. */
  private def decoder[T](meaning: Map[String, T], symbols: String*): Decoder[T] = schema => {
    require(schema.getEnumSymbols == symbols.asJava, s"Not the schema of the old data: $schema")
    symbol => meaning(symbol.toString)
  }

  private def enumOf(name: String, symbols: String*): Schema = SchemaBuilder.enumeration(name).symbols(symbols*)

  private def recordOf(name: String, field: String, schema: Schema): Schema =
    SchemaBuilder.record(name).fields().name(field).`type`(schema).noDefault().endRecord()

  test("names that are swapped by annotations: the data has to be converted, although each case is written as its own name") {
    val schema = enumOf("Swapped", "Small", "Large")
    val box = recordOf("Box", "size", schema)
    val boxes = List(Box(Swapped.Small), Box(Swapped.Large))
    def write(encoder: Encoder[Box]): Array[Byte] = {
      val out = new ByteArrayOutputStream()
      val stream = AvroOutputStream.binary[Box](box, encoder).to(out).build()
      stream.write(boxes)
      stream.close()
      out.toByteArray
    }
    def read(bytes: Array[Byte], decoder: Decoder[Box]): List[Box] =
      AvroInputStream.binary[Box](using decoder).from(bytes).build(box, box).iterator.toList

    val byName = EnumCodec[Swapped](EnumMapping.ByName)
    val old = write(Encoder[Box])
    val meaning = meaningOf(Encoder[Swapped], schema)(Swapped.values*)
    meaning shouldBe Map("Small" -> Swapped.Small, "Large" -> Swapped.Large)
    // Step 2 says that the codec by name would read other values, and it does.
    misread(meaning, schema)(byName) shouldBe Set("Small", "Large")
    read(old, BoxByName.decoder) shouldBe boxes.reverse
    // After step 3 it reads the right ones.
    val converter = {
      given Decoder[Swapped] = decoder(meaning, "Small", "Large")
      Decoder.derived[Box]
    }
    read(old, converter) shouldBe boxes
    read(write(BoxByName.encoder), BoxByName.decoder) shouldBe boxes
    // With the derived schema, there is nothing to convert.
    misread(meaningOf(Encoder[Swapped], AvroSchema[Swapped])(Swapped.values*), AvroSchema[Swapped])(byName) shouldBe empty
  }

  test("a case that the codec by name does not know by its old name says so, and an alias makes it right") {
    val schema = enumOf("Format", "Huge", "Normal", "Little")
    intercept[Avro4sEncodingException](EnumCodec[Format](EnumMapping.ByName).encode(schema)(Format.Big)).getMessage should include("@AvroAlias")
    // The old program had the case Huge, which is Big today.
    val meaning = Map("Huge" -> Wide.Big, "Normal" -> Wide.Normal, "Little" -> Wide.Little)
    misread(meaning, schema)(EnumCodec(EnumMapping.ByName)) shouldBe empty
  }

  test("cases that are equal to each other are told apart") {
    val schema = enumOf("Same", "Second", "First")
    val meaning = meaningOf(Encoder[Same], schema)(First, Second)
    meaning.map((symbol, value) => symbol -> value.getClass) shouldBe Map("Second" -> First.getClass, "First" -> Second.getClass)
    misread(meaning, schema)(EnumCodec(EnumMapping.ByName)) shouldBe Set("First", "Second")
  }

  test("a case that is written as its alias, and not as its name, is read right: there is nothing to convert") {
    val schema = enumOf("Kept", "Earlier", "Other", "Now")
    val meaning = meaningOf(Encoder[Kept], schema)(Kept.values*)
    meaning shouldBe Map("Earlier" -> Kept.Now, "Other" -> Kept.Other)
    // The codec by name writes Now with its name, which the old program did not.
    written(EnumCodec[Kept](EnumMapping.ByName), schema)(Kept.values*) shouldBe Seq("Now", "Other")
    misread(meaning, schema)(EnumCodec(EnumMapping.ByName)) shouldBe empty
  }

  test("a case with the name of its enum: the derived schema has its name in Scala, which needs an alias") {
    val schema = AvroSchema[Phase]
    intercept[Avro4sEncodingException](EnumCodec[Stage](EnumMapping.ByName).encode(AvroSchema[Stage])(Stage.Ready))
    misread(meaningOf(Encoder[Phase], schema)(Phase.values*), schema)(EnumCodec(EnumMapping.ByName)) shouldBe empty
    val stages = AvroSchema[Stage]
    misread(meaningOf(Encoder[Stage], stages)(Stage.values*), stages)(EnumCodec(EnumMapping.ByName)) shouldBe Set("Ready")
  }

  test("an enum that extends java.lang.Enum: the derived schema does not say what the symbols mean") {
    val schema = AvroSchema[Rank]
    schema.getEnumSymbols.asScala shouldBe Seq("Low", "High")
    meaningOf(Encoder[Rank], schema)(Rank.values*) shouldBe Map("High" -> Rank.Low, "Low" -> Rank.High)
    written(EnumCodec[Rank](EnumMapping.LegacyPositional), schema)(Rank.values*) shouldBe written(Encoder[Rank], schema)(Rank.values*)
    misread(meaningOf(Encoder[Rank], schema)(Rank.values*), schema)(EnumCodec(EnumMapping.ByName)) shouldBe Set("Low", "High")
  }

  test("nested sealed traits: the order of the cases does not say what the symbols mean") {
    val animals = Seq[Animal](Wild.Wolf, Wild.Bear, Home.Cat, Home.Dog)
    val byName = EnumCodec[Animal](EnumMapping.ByName)
    val inOrder = enumOf("Animal", "Wolf", "Bear", "Cat", "Dog")
    misread(meaningOf(Encoder[Animal], inOrder)(animals*), inOrder)(byName) should have size 4
    misread(meaningOf(Encoder[Animal], AvroSchema[Animal])(animals*), AvroSchema[Animal])(byName) shouldBe empty
  }

  test("data of a released version is read as what its symbols mean, and written again by name") {
    val symbols = schemaOf("reordered").getField("size").schema
    val sizeOf = Map[Size, Format](Small -> Format.Little, Medium -> Format.Normal, Large -> Format.Big)
    // Released versions write what Encoder[Size] writes, see EnumFixtureTest.
    val meaning = meaningOf(Encoder[Size], symbols)(Small, Medium, Large).map((symbol, size) => symbol -> sizeOf(size))
    // The cases have other names today. With their old names as aliases, step 2 says that the data is wrong.
    written(Encoder[Size], symbols)(Small, Medium, Large) shouldBe Seq("Large", "Small", "Medium")
    val renamed = Map[Format, Renamed](Format.Big -> Renamed.Big, Format.Normal -> Renamed.Normal, Format.Little -> Renamed.Little)
    misread(meaning.map((symbol, format) => symbol -> renamed(format)), symbols)(EnumCodec(EnumMapping.ByName)) shouldBe Set("Large", "Small", "Medium")
    // With the symbols that were written as aliases, avro4s reads this data right, and step 2 says so. But
    // data in which each symbol means what it says, as fastavro wrote it, is then read as other values.
    val misnamedOf = Map[Format, Misnamed](Format.Big -> Misnamed.Big, Format.Normal -> Misnamed.Normal, Format.Little -> Misnamed.Little)
    misread(meaning.map((symbol, format) => symbol -> misnamedOf(format)), symbols)(EnumCodec(EnumMapping.ByName)) shouldBe empty
    val misnamed = EnumCodec[Misnamed](EnumMapping.ByName).decode(symbols)
    val (_, external) = plainRecords(bytes("external/reordered.avro"))
    external.map(_.get("size")).distinct.map(symbol => symbol.toString -> misnamed(symbol).toString).toMap shouldBe
      Map("Large" -> "Little", "Small" -> "Normal", "Medium" -> "Big")
    given Decoder[Format] = decoder(meaning, "Large", "Small", "Medium")
    given Encoder[Format] = EnumCodec(EnumMapping.ByName)
    given Decoder[Item] = Decoder.derived[Item]
    val items = AvroInputStream.data[Item].from(bytes("released/reordered.avro")).build.iterator.toList
    items shouldBe Shirt.all.map(shirt => Item(shirt.id, sizeOf(shirt.size)))
    // Data with another schema is an error, and not the default of the field.
    val other = AvroInputStream.data[Item].from(bytes("released/derived.avro")).build.tryIterator.toList
    other should have size Shirt.all.size
    other.foreach(_.failed.get.getMessage should include("Not the schema of the old data"))
    // With any order of the symbols, other programs find the right ones.
    val itemSchema = SchemaBuilder.record("Item").fields().requiredInt("id")
      .name("size").`type`(enumOf("Format", "Normal", "Little", "Big")).noDefault().endRecord()
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.data[Item](itemSchema, Encoder.derived[Item]).to(out).build()
    stream.write(items)
    stream.close()
    plainRecords(out.toByteArray)._2.map(_.get("size").toString) shouldBe items.map(_.size.toString)
  }
}
