package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalacheck.{Arbitrary, Gen, Properties}
import org.scalacheck.Prop.forAll

import scala.util.Try

object TransientTypeProperties extends Properties("Transient parameter types") {
  import DirectDecodeSupport.*
  import TransientTypeTest.{given, *}

  private def missing(f: => Any): Boolean =
    Try(f).failed.toOption.exists {
      case e: Avro4sDecodingException => e.value == "local"
      case _ => false
    }

  private def rejects[T](decoder: Decoder[T], target: Schema, bytes: Array[Byte]): Boolean =
    missing(generic(decoder, target, bytes)) && missing(direct(decoder, target, bytes))

  property("a wrapped option never replaces a present inner record with the enclosing default") = {
    val target = AvroSchema[Envelope]
    val decoder = Decoder[Envelope]
    forAll(Arbitrary.arbitrary[Int], Gen.alphaNumStr) { (n, tail) =>
      val bytes = rawBytes { out =>
        out.writeInt(n)
        out.writeString(tail)
      }
      rejects(decoder, target, bytes) && rejects(decoder.strict, target, bytes)
    }
  }

  property("the declared Scala type decides whether erased transient fields accept None") = {
    val scalar = Decoder[ScalarUnion]
    val product = Decoder[RecordUnion]
    val path = Decoder[TextEnv.Entry]
    val matched = Decoder[Matched[Int]]
    val nullable = Decoder[NullableUnion]
    forAll { (n: Int) =>
      val bytes = rawBytes(_.writeInt(n))
      rejects(scalar, schema, bytes) && rejects(product, schema, bytes) &&
        rejects(path, schema, bytes) && rejects(matched, schema, bytes) &&
        generic(nullable, schema, bytes) == NullableUnion(n, None) &&
        direct(nullable, schema, bytes) == NullableUnion(n, None)
    }
  }
}
