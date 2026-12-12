package com.sksamuel.avro4s.cats

import _root_.cats.data.{NonEmptyChain, NonEmptyList, NonEmptyVector, Validated, ValidatedNel}
import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalacheck.Properties
import org.scalacheck.Prop.forAll

import scala.jdk.CollectionConverters.*
import scala.util.Try

object NonEmptyCollectionProperties extends Properties("Cats collections") {
  import NonEmptyCollectionsTest.{Item, Tone}

  // The wire format of each non-empty collection is the ordinary Avro array.
  private def arrays[A: SchemaFor: Encoder: Decoder](values: List[A]): Boolean = {
    val bytes = AvroUtil.toBin(values)
    val schema = AvroSchema[List[A]]
    def compatible[T: SchemaFor: Encoder: Decoder](expected: T): Boolean =
      AvroSchema[T] == schema && AvroUtil.toBin(expected).sameElements(bytes) &&
        AvroUtil.fromBin[T](bytes, schema) == expected

    compatible(NonEmptyList.fromListUnsafe(values)) &&
      compatible(NonEmptyVector.fromVectorUnsafe(values.toVector)) &&
      compatible(NonEmptyChain.fromSeq(values).get)
  }

  property("records retain order and duplicates across all three representations") =
    forAll { (head: Int, tail: List[Int]) =>
      arrays((head :: tail).map(id => Item(id, s"識別-$id")))
    }

  property("enum arrays resolve every item against the enum schema") =
    forAll { (head: Boolean, tail: List[Boolean]) =>
      arrays((head :: tail).map(loud => if (loud) Tone.Loud else Tone.Soft))
    }

  property("native and Java arrays use the item schema exactly once and reject empty input") =
    forAll { (offset: Int, values: List[Int]) =>
      val item = Schema.create(Schema.Type.INT)
      item.addProp("offset", offset.toString)
      val schema = Schema.createArray(item)
      var prepared = 0
      given Decoder[Int] = new Decoder[Int] {
        def decode(s: Schema): Any => Int = {
          prepared += 1
          val delta = s.getProp("offset").toInt
          value => value.asInstanceOf[Int] + delta
        }
      }
      val list = Decoder[NonEmptyList[Int]].decode(schema)
      val vector = Decoder[NonEmptyVector[Int]].decode(schema)
      val chain = Decoder[NonEmptyChain[Int]].decode(schema)
      val expected = values.map(_ + offset)
      List[Any](values.toArray, values.asJava).forall { input =>
        if (values.isEmpty) Try(list(input)).isFailure && Try(vector(input)).isFailure && Try(chain(input)).isFailure
        else list(input).toList == expected && vector(input).toVector == expected.toVector &&
          chain(input).toNonEmptyList.toList == expected
      } && prepared == 3
    }

  property("ValidatedNel preserves success or the full sequence of errors") =
    forAll { (value: Int, codes: List[Int]) =>
      val results = List[ValidatedNel[String, Int]](
        Validated.Valid(value),
        Validated.Invalid(NonEmptyList("first", codes.map(_.toString)))
      )
      results.forall(result => AvroUtil.fromBin[ValidatedNel[String, Int]](AvroUtil.toBin(result)) == result)
    }
}
