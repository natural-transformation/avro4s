package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalacheck.{Arbitrary, Gen, Properties}
import org.scalacheck.Prop.forAll

import scala.util.{Try, Using}

object TransientFieldProperties extends Properties("Transient record fields") {
  import DirectDecodeSupport.*
  import TransientFieldTest.*

  // An absent inner record is legal. A present one must never become None
  // just because its transient parameter would fail to cast.
  case class Row(inner: Option[Inner] = None, tail: String)

  private val schema = AvroSchema[Row]
  private val readers = List(Decoder[Row], Decoder[Row].strict)

  property("a failed transient consumes its entire row without taking the outer default") =
    forAll(Arbitrary.arbitrary[Int], Gen.alphaNumStr, Gen.alphaNumStr) { (n, first, next) =>
      val bytes = rawBytes { out =>
        out.writeIndex(1)
        out.writeInt(n)
        out.writeString(first)
        out.writeIndex(0)
        out.writeString(next)
      }
      readers.forall { decoder =>
        List(schema, genericOnly(schema)).forall { writer =>
          Using.resource(AvroInputStream.binary[Row](using decoder).from(bytes).build(writer, schema)) { input =>
            val it = input.iterator
            val error = Try(it.next()).failed.toOption
            error.exists {
              case e: Avro4sDecodingException => e.value == "local" && e.getMessage.contains("useDefault = true")
              case _ => false
            } && it.next() == Row(None, next) && !it.hasNext
          }
        }
      }
    }

  property("an explicit transient default preserves every written field in nested records") = {
    val valid = AvroSchema[Valid]
    val decoder = Decoder[Valid]
    forAll(Arbitrary.arbitrary[Int], Gen.alphaNumStr) { (n, tail) =>
      val bytes = rawBytes { out =>
        out.writeInt(n)
        out.writeString(tail)
      }
      val expected = Valid(Fixed(n, "fresh"), tail)
      List(decoder, decoder.strict).forall { reader =>
        direct(reader, valid, bytes) == expected && generic(reader, valid, bytes) == expected
      }
    }
  }

  property("a bare optional transient ignores both its Scala default and any old writer value") = {
    val old = Schema.createRecord("Optional", null, null, false)
    old.setFields(java.util.List.of(new Schema.Field("written", Schema.create(Schema.Type.INT)),
                                   new Schema.Field("local", Schema.create(Schema.Type.STRING))))
    val decoder = Decoder[Optional]
    forAll(Arbitrary.arbitrary[Int], Gen.alphaNumStr) { (n, local) =>
      val bytes = binaryOf(old, recordOf(old, "written" -> n, "local" -> local))
      List(decoder, decoder.strict).forall { reader =>
        direct(reader, old, bytes) == Optional(n, None) && generic(reader, old, bytes) == Optional(n, None)
      }
    }
  }
}
