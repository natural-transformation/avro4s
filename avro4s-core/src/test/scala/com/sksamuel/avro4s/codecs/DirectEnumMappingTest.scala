package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object DirectEnumMappingTest {
  enum Level {
    case Low
    @AvroAlias("Top") case High
  }
  sealed trait Size
  case object Small extends Size
  case object Large extends Size
  case class Box(id: Int, level: Level, size: Size, spare: Option[Size], all: List[Level])
  case class DefaultBox(id: Int, level: Level = Level.Low)

  object Derived {
    val encoder: Encoder[Box] = Encoder[Box]
    val decoder: Decoder[Box] = Decoder[Box]
  }
  object ByName {
    given Codec[Level] = EnumCodec(EnumMapping.ByName)
    given Codec[Size] = EnumCodec(EnumMapping.ByName)
    val encoder: Encoder[Box] = Encoder[Box]
    val decoder: Decoder[Box] = Decoder[Box]
    val defaultDecoder: Decoder[DefaultBox] = Decoder[DefaultBox]
  }
  object LegacyPositional {
    given Codec[Level] = EnumCodec(EnumMapping.LegacyPositional)
    given Codec[Size] = EnumCodec(EnumMapping.LegacyPositional)
    val encoder: Encoder[Box] = Encoder[Box]
    val decoder: Decoder[Box] = Decoder[Box]
  }
  val levelByName: Codec[Level] = EnumCodec(EnumMapping.ByName)
  val levelByPosition: Codec[Level] = EnumCodec(EnumMapping.LegacyPositional)
  val derivedLevel: (Encoder[Level], Decoder[Level]) = (Encoder[Level], Decoder[Level])
  val sizeByName: Codec[Size] = EnumCodec(EnumMapping.ByName)
}

/**
  * Both enum mappings on the direct path. Reading and writing directly has to give what the generic
  * path gives, errors too. And a derived codec stays positional there, as in all versions 5.x.
  */
class DirectEnumMappingTest extends AnyFunSuite with Matchers {
  import DirectEnumMappingTest.*
  import DirectDecodeSupport.*

  private def enumOf(name: String, symbols: String*): Schema = SchemaBuilder.enumeration(name).symbols(symbols*)
  private def nullable(schema: Schema) = Schema.createUnion(Schema.create(Schema.Type.NULL), schema)

  private def boxSchema(level: Schema, size: Schema): Schema =
    SchemaBuilder.record("Box").fields().requiredInt("id").name("level").`type`(level).noDefault()
      .name("size").`type`(size).noDefault().name("spare").`type`(nullable(size)).noDefault()
      .name("all").`type`(Schema.createArray(level)).noDefault().endRecord()

  // In the order of the cases, in another one, with one symbol more, and with one that is an alias.
  private val levels = Seq(Seq("Low", "High"), Seq("High", "Low"), Seq("Extra", "High", "Low"), Seq("Top", "Low")).map(enumOf("Level", _*))
  private val sizes = Seq(Seq("Small", "Large"), Seq("Large", "Small"), Seq("Large", "Huge", "Small")).map(enumOf("Size", _*))

  private val boxes = for (level <- Level.values.toList; size <- List[Size](Small, Large); spare <- List[Option[Size]](None, Some(Small), Some(Large)))
    yield Box(1, level, size, spare, List(Level.High, Level.Low, level))

  /** The bytes, or the error, of writing directly. */
  private def writeDirectly[T](encoder: Encoder[T], schema: Schema, value: T): Either[(Class[?], String), Seq[Byte]] =
    outcome(rawBytes(encoder.directWriter(schema).write(value, _)).toSeq)

  private def writeGenerically[T](encoder: Encoder[T], schema: Schema, value: T): Either[(Class[?], String), Seq[Byte]] =
    outcome(write(encoder, schema, value).toSeq)

  for ((name, encoder, decoder) <- Seq(("derived", Derived.encoder, Derived.decoder), ("by name", ByName.encoder, ByName.decoder),
    ("by position", LegacyPositional.encoder, LegacyPositional.decoder)))
    test(s"$name: enums in all places, with any schema, have the same bytes and values on both paths") {
      for (level <- levels; size <- sizes; box <- boxes) withClue(s"$level, $size, $box: ") {
        val schema = boxSchema(level, size)
        val written = writeGenerically(encoder, schema, box)
        writeDirectly(encoder, schema, box) shouldBe written
        for (bytes <- written) {
          val (generic, direct) = bothOutcomes(decoder, schema, bytes.toArray)
          direct shouldBe generic
          generic shouldBe (Right(normalize(box)), 0)
        }
      }
    }

  test("a derived codec is positional on the direct path, and one by name is not") {
    val schema = enumOf("Level", "High", "Low")
    val (encoder, decoder) = derivedLevel
    // The symbol High has the index 0.
    writeDirectly(encoder, schema, Level.Low) shouldBe Right(Seq[Byte](0))
    writeDirectly(levelByPosition, schema, Level.Low) shouldBe Right(Seq[Byte](0))
    writeDirectly(levelByName, schema, Level.Low) shouldBe Right(Seq[Byte](2))
    for ((reader, expected) <- Seq(decoder -> Level.Low, levelByPosition -> Level.Low, levelByName -> Level.High))
      direct(reader, schema, Array[Byte](0)) shouldBe expected
  }

  test("an enum codec is read and written directly") {
    val schema = enumOf("Level", "High", "Low")
    for (codec <- Seq(levelByName, levelByPosition)) {
      codec.directReader(schema).getClass.getSimpleName shouldBe "EnumDirectReader"
      codec.directWriter(schema).getClass.getSimpleName shouldBe "EnumCodecDirectWriter"
    }
  }

  test("by name, errors are the same on both paths") {
    val schemas = Seq(enumOf("Level", "Low"), enumOf("Level", "LOW", "HIGH"), Schema.create(Schema.Type.STRING), nullable(enumOf("Level", "Low")))
    for (schema <- schemas; value <- Level.values) withClue(s"$schema, $value: ") {
      writeDirectly(levelByName, schema, value) shouldBe writeGenerically(levelByName, schema, value)
      outcome(levelByName.directReader(schema)).left.toOption shouldBe outcome(levelByName.decode(schema)).left.toOption
    }
  }

  test("by name, an enum is written straight into a union") {
    val level = enumOf("Level", "High", "Low")
    rawBytes(out => levelByName.directWriter(level).writeInUnion(Level.Low, nullable(level), out) shouldBe true).toSeq shouldBe Seq[Byte](2, 2)
  }

  test("by name, the error names the case that has no symbol") {
    for ((symbol, missing) <- Seq("High" -> Level.Low, "Low" -> Level.High)) {
      val schema = enumOf("Level", symbol)
      writeDirectly(levelByName, schema, missing).left.toOption.get._2 should include(s"no symbol $missing.")
      writeDirectly(levelByName, schema, missing) shouldBe writeGenerically(levelByName, schema, missing)
    }
  }

  test("by name, a symbol without a case is one error, and the values after it are read") {
    val level = enumOf("Level", "Low", "Middle", "High")
    val schema = SchemaBuilder.record("DefaultBox").fields().requiredInt("id").name("level").`type`(level).noDefault().endRecord()
    def box(id: Int, name: String) = recordOf(schema, "id" -> id, "level" -> new GenericData.EnumSymbol(level, name))
    val bytes = binaryOf(schema, box(1, "High"), box(2, "Middle"), box(3, "High"))
    // The field has a default.
    val (generic, direct) = bothStreams(ByName.defaultDecoder, schema, bytes)
    direct shouldBe generic
    direct shouldBe List(DefaultBox(1, Level.High), DefaultBox(2, Level.Low), DefaultBox(3, Level.High)).map(value => Right(normalize(value)))
    // Without one.
    val (genericLevels, directLevels) = bothStreams(levelByName, level, binaryOf(level, Seq("High", "Middle", "Low").map(new GenericData.EnumSymbol(level, _))*))
    directLevels shouldBe genericLevels
    directLevels.map(_.asInstanceOf[Either[?, ?]].isRight) shouldBe List(true, false, true)
  }

  test("by name, an enum that does not fit the schema is an error, also in a field with a default") {
    val level = enumOf("Level", "LOW", "HIGH")
    val schema = SchemaBuilder.record("DefaultBox").fields().requiredInt("id").name("level").`type`(level).noDefault().endRecord()
    val record = recordOf(schema, "id" -> 1, "level" -> new GenericData.EnumSymbol(level, "HIGH"))
    val (generic, direct) = bothStreams(ByName.defaultDecoder, schema, binaryOf(schema, record, record))
    direct shouldBe generic
    for (case result: Either[?, ?] <- direct) result.left.toOption.map { case (error: Class[?], _) => classOf[Avro4sConfigurationException].isAssignableFrom(error) } shouldBe Some(true)
    direct should have size 2
  }

  test("by name, a record that cannot be written leaves nothing in the stream") {
    val schema = boxSchema(enumOf("Level", "Low"), enumOf("Size", "Large", "Small"))
    val good = Box(1, Level.Low, Small, Some(Large), List(Level.Low))
    val out = new java.io.ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Box](schema, ByName.encoder).to(out).build()
    stream.write(good)
    for (bad <- Seq(good.copy(level = Level.High), good.copy(all = List(Level.Low, Level.High))))
      intercept[Avro4sEncodingException](stream.write(bad)).getMessage should include("no symbol High")
    stream.write(good.copy(id = 2))
    stream.close()
    AvroInputStream.binary[Box](using ByName.decoder).from(out.toByteArray).build(schema, schema).iterator.toList shouldBe
      List(good, good.copy(id = 2))
  }

  test("by name, a decoder that was used can still be serialized") {
    def copy[T](value: T): T = {
      val out = new java.io.ByteArrayOutputStream()
      new java.io.ObjectOutputStream(out).writeObject(value)
      new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(out.toByteArray)).readObject().asInstanceOf[T]
    }
    val schema = enumOf("Size", "Large", "Small")
    val decode = sizeByName.decode(schema)
    val large = new GenericData.EnumSymbol(schema, "Large")
    decode(large) shouldBe Large
    copy(decode)(large) shouldBe Large
    copy(sizeByName.directWriter(schema)).write(Small, org.apache.avro.io.EncoderFactory.get().directBinaryEncoder(new java.io.ByteArrayOutputStream(), null))
  }
}
