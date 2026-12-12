package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes}
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalacheck.{Arbitrary, Gen, Properties}
import org.scalacheck.Prop.forAll

import scala.util.{Try, Using}

object DerivedEnumProperties extends Properties("Derived enum safety") {
  import DerivedEnumSafetyTest.{Message, OnlyData, Palette, Shape, State}

  private val shapes = AvroSchema[Shape]
  private val genericShape = Encoder[Shape].encode(shapes)
  private val directShape = Encoder[Shape].directWriter(shapes)
  private val shapeDefaults = SchemaFor[Shape]
  private val optionalDefaults = SchemaFor[Option[Shape]]

  private def rejects(value: => Any): Boolean =
    Try(value).failed.toOption.exists(_.isInstanceOf[Avro4sEncodingException])

  property("an all-parameterized enum derives a schema but rejects every write before emitting bytes") = {
    val schema = AvroSchema[OnlyData]
    val encoder = Encoder[OnlyData]
    val encode = encoder.encode(schema)
    val writer = encoder.directWriter(schema)
    forAll { (n: Int) =>
      val cases = List[OnlyData](OnlyData.Circle(n), OnlyData.Square(n))
      schema.getType == Schema.Type.ENUM && cases.forall(value => rejects(encode(value))) &&
        rawBytes(out => cases.foreach(value => require(rejects(writer.write(value, out))))).isEmpty
    }
  }

  property("renamed defaults work for missing fields without an enum-level fallback") = {
    val palette = new Schema.Parser().parse(AvroSchema[Palette].toString)
    val older = SchemaBuilder.record(palette.getFullName).fields().requiredInt("id").endRecord()
    val decoder = Decoder[Palette]
    forAll { (id: Int) =>
      val bytes = rawBytes(_.writeInt(id))
      Using.resource(AvroInputStream.binary[Palette](using decoder).from(bytes).build(older, palette)) { in =>
        in.iterator.toList == List(Palette(id))
      }
    }
  }

  property("no radius, including zero, can be erased by an enum value or default") =
    forAll { (radius: Int) =>
      val disc = Shape.Disc(radius)
      rejects(genericShape(disc)) && rejects(shapeDefaults.enumDefault(disc)) &&
        rejects(optionalDefaults.enumDefault(Some(disc)))
    }

  property("failed writes leave the exact original sequence of singleton ordinals") =
    forAll { (radii: List[Option[Int]]) =>
      val bytes = rawBytes { out =>
        radii.foreach {
          case Some(n) => require(rejects(directShape.write(Shape.Disc(n), out)))
          case None => directShape.write(Shape.Point, out)
        }
      }
      val expected = rawBytes { out =>
        radii.filter(_.isEmpty).foreach(_ => out.writeEnum(shapes.getEnumOrdinal("Point")))
      }
      bytes.sameElements(expected)
    }

  private val reader = new Schema.Parser().parse(AvroSchema[Message].toString)
  private val state = reader.getField("state").schema()
  private val messageDecoder = Decoder[Message]

  property("new writer symbols use the renamed enum default and absent options use the field default") =
    forAll(Gen.alphaNumStr, Arbitrary.arbitrary[Int], Gen.choose(0, 2)) { (suffix, id, index) =>
      val oldState = Schema.createEnum(state.getName, null, state.getNamespace,
        java.util.List.of("Empty", "Future_" + suffix, "READY"))
      val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id")
        .name("state").`type`(oldState).noDefault().endRecord()
      val bytes = rawBytes { out =>
        out.writeInt(id)
        out.writeEnum(index)
      }
      val expected = if (index == 0) State.Empty else State.Ready
      Using.resource(AvroInputStream.binary[Message](using messageDecoder).from(bytes).build(writer, reader)) { in =>
        in.iterator.toList == List(Message(id, expected, Some(State.Ready)))
      }
    }

  private val positionalEncoder = Encoder[State]
  private val positionalDecoder = Decoder[State]
  private val byName = EnumCodec[State](EnumMapping.ByName)

  property("schema reordering keeps derived 5.x positions and explicit name-based mapping distinct") =
    forAll(Arbitrary.arbitrary[Boolean], Gen.listOf(Gen.oneOf(State.Empty, State.Ready))) { (reverse, values) =>
      val symbols = if (reverse) java.util.List.of("Empty", "READY") else java.util.List.of("READY", "Empty")
      val schema = Schema.createEnum(state.getName, null, state.getNamespace, symbols)
      def check(encoder: Encoder[State], decoder: Decoder[State], named: Boolean): Boolean = {
        val encode = encoder.encode(schema)
        val writer = encoder.directWriter(schema)
        values.forall { value =>
          // @AvroSortPriority puts Ready first, regardless of the declaration order.
          val position = if (value == State.Ready) 0 else 1
          val ordinal = if (named && reverse) 1 - position else position
          val expected = rawBytes(_.writeEnum(ordinal))
          encode(value).toString == symbols.get(ordinal) &&
            rawBytes(writer.write(value, _)).sameElements(expected) &&
            generic(decoder, schema, expected) == value && direct(decoder, schema, expected) == value
        }
      }
      check(positionalEncoder, positionalDecoder, false) && check(byName, byName, true)
    }
}
