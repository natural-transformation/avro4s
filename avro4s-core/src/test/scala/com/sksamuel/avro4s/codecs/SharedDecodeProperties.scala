package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.SchemaBuilder
import org.apache.avro.io.DecoderFactory
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Prop.forAll

import java.io.EOFException
import scala.util.Try

object SharedDecodeProperties extends Properties("Shared codec derivations") {
  import DirectDecodeCoverageTest.{Animal, Cat, Colour, Dog, Inner, Vectors}
  import DirectDecodeDifferentialTest.{Inner as Child, Outer2, Pair}
  import DirectDecodeCoverageTest.Shared.given
  import DirectDecodeDifferentialTest.Shared.given
  import DirectDecodeSupport.{generic, normalize, rawBytes, write}

  // Keep the derived instances and one prepared reader across trials. Compare
  // a fresh generic read for each value with one continuous multi-datum input.
  private final class Reused[T](using sf: SchemaFor[T], encoder: Encoder[T], decoder: Decoder[T]) {
    private val schema = sf.schema
    private val reader = decoder.directReader(schema)

    def equivalent(values: List[T], blockSize: Int): Boolean = {
      val chunks = values.map(value => write(encoder, schema, value, blockSize))
      val expected = chunks.map(chunk => generic(decoder, schema, chunk))
      val in = DecoderFactory.get().binaryDecoder(chunks.iterator.flatMap(_.iterator).toArray, null)
      val actual = values.map(_ => DirectStreamReading.read(reader, in))
      in.isEnd && expected == values && actual.map(normalize) == expected.map(normalize)
    }
  }

  private val text = Gen.resize(12, Gen.listOf(Gen.oneOf("a", "ℤ", "日", "😀", "\u0000"))).map(_.mkString)
  private val block = Gen.oneOf(0, 1, 7, 32, 64)
  private val inner = for {
    name <- Gen.option(text)
    values <- Gen.resize(10, Gen.listOf(Gen.option(arbitrary[Int])))
  } yield Inner(name, values)

  private val nested = new Reused[List[Option[Inner]]]
  property("absent and present nested records remain distinct across array blocks") =
    forAll(Gen.resize(12, Gen.listOf(Gen.option(inner))), block) { (items, size) =>
      nested.equivalent(List(items, Nil, None :: items.reverse, items), size)
    }

  private val vectors = new Reused[Vectors]
  property("vector builders keep every value across growth thresholds and empty records") =
    forAll(Gen.listOf(arbitrary[Int]), text, block) { (numbers, label, size) =>
      val ints = numbers.toVector
      val value = Vectors(ints, ints.map(i => label + i))
      val empty = Vectors(Vector.empty, Vector.empty)
      vectors.equivalent(List(value, empty, value.copy(strings = value.strings.reverse)), size)
    }

  private val animals = new Reused[List[Animal]]
  private val colours = new Reused[Option[Colour]]
  property("reusing union and enum decoders never retains a previous branch or symbol") =
    forAll(text, arbitrary[Int], Gen.oneOf(Colour.values.toList), block) { (name, lives, colour, size) =>
      val entries = List[Animal](Cat(lives), Dog(name), Cat(0))
      animals.equivalent(List(entries, Nil, entries.reverse), size) &&
        colours.equivalent(List(Some(colour), None, Some(Colour.Red), Some(colour)), size)
    }

  private val records = new Reused[Outer2]
  property("repeated and distinct child objects give the original nested records") =
    forAll(text, arbitrary[Int], block) { (name, count, size) =>
      val child = Child(name, count)
      records.equivalent(List(Outer2(child), Outer2(child.copy(count = ~count)), Outer2(child)), size)
    }

  private val pairSchema = AvroSchema[Pair]
  private val reversed = SchemaBuilder.record(pairSchema.getName).namespace(pairSchema.getNamespace)
    .fields().requiredString("second").requiredInt("first").endRecord()
  private val pairs = Decoder[Pair]
  private val normalReader = pairs.directReader(pairSchema)
  private val reversedReader = pairs.directReader(reversed)

  property("prepared field positions stay independent across layouts and truncated inputs") =
    forAll(arbitrary[Int], text) { (n, s) =>
      val normal = rawBytes { out =>
        out.writeInt(n)
        out.writeString(s)
      }
      val other = rawBytes { out =>
        out.writeString(s)
        out.writeInt(n)
      }
      def read(reader: DirectReader[Pair], bytes: Array[Byte]): Pair = {
        val in = DecoderFactory.get().binaryDecoder(bytes, null)
        val pair = DirectStreamReading.read(reader, in)
        require(in.isEnd)
        pair
      }
      val value = Pair(n, s)
      read(normalReader, normal) == value && read(reversedReader, other) == value &&
        Try(read(normalReader, normal.dropRight(1))).failed.toOption.exists(_.isInstanceOf[EOFException]) &&
        read(reversedReader, other) == value && read(normalReader, normal) == value
    }
}
