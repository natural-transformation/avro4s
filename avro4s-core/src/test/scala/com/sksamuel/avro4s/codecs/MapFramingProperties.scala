package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroInputStream, AvroOutputStream, AvroSchema, Encoder}
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream
import scala.util.Using

object MapFramingProperties extends Properties("Map framing") {
  import DirectEncodeFixtures.genericBytes
  import DirectEncodeMapOrderTest.ordered

  private val schema = AvroSchema[Map[String, Int]]
  private val encoder = Encoder[Map[String, Int]]
  private val entries = for {
    size <- Gen.oneOf(2, 4, 8, 9, 12, 32)
    keys <- Gen.listOfN(size - 1, Gen.oneOf("Aa", "BB", "a", "", "東京", "key"))
    values <- Gen.listOfN(size, arbitrary[Int])
  } yield (keys :+ keys.head).zip(values)

  property("repeated keys preserve the last value and leave the next map readable") =
    forAll(entries, arbitrary[Int]) { (pairs, marker) =>
      val first = ordered(pairs)
      val next = Map("tail" -> marker)
      val out = new ByteArrayOutputStream()
      Using.resource(AvroOutputStream.binary(schema, encoder).to(out).build()) { stream =>
        stream.write(first)
        stream.write(next)
      }
      val bytes = out.toByteArray
      val expected = genericBytes(encoder, schema, first) ++ genericBytes(encoder, schema, next)
      bytes.sameElements(expected) && Using.resource(AvroInputStream.binary[Map[String, Int]].from(bytes).build(schema, schema)) {
        in => in.iterator.toList == List(pairs.toMap, next)
      }
    }
}
