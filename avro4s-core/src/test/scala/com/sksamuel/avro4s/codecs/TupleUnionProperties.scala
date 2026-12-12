package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.enums.{EitherJavaEnumTest, OldPace, Pace}
import org.apache.avro.{LogicalTypes, Schema}
import org.apache.avro.generic.{GenericData, GenericRecord}
import org.apache.avro.util.Utf8
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Prop.forAll

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.jdk.CollectionConverters.*
import scala.util.Try

object TupleUnionProperties extends Properties("Tuple and Either codecs") {
  import DirectDecodeSupport.{direct, rawBytes}
  import DirectEncodeFixtures.{directBytes, genericBytes}
  import EitherRecordUnionTest.{Shape, Circle, Rejected, Square}

  private val text = Gen.listOf(Gen.oneOf("a", "Z", "0", "é", "日", "😀", "\u0000")).map(_.mkString)

  // BYTES and STRING have identical wire framing. Check the in-memory type too,
  // so choosing the right value but preparing it with the wrong schema is visible.
  private def checkTuple[T <: Product: Encoder](arity: Int, tuple: Vector[String] => T): Unit = {
    val orders = Vector.range(0, arity).permutations.toVector
    val encoder = Encoder[T]
    property(s"Tuple$arity uses field names for storage and schema order on the wire") =
      forAll(Gen.choose(0, orders.size - 1), text, text, text, text, text) { (index, a, b, c, d, e) =>
        val positions = orders(Math.floorMod(index, orders.size))
        val values = Vector(a, b, c, d, e).take(arity)
        val fields = positions.map { i =>
          val kind = if (i % 2 == 0) Schema.Type.BYTES else Schema.Type.STRING
          new Schema.Field(s"_${i + 1}", Schema.create(kind))
        }
        val schema = Schema.createRecord(s"Tuple$arity", null, "tuples", false, fields.asJava)
        val value = tuple(values)
        val record = encoder.encode(schema)(value).asInstanceOf[GenericRecord]
        val named = values.indices.forall { i =>
          val actual = record.get(s"_${i + 1}")
          if (i % 2 == 0) actual == ByteBuffer.wrap(values(i).getBytes(UTF_8))
          else actual == new Utf8(values(i))
        }
        val expected = rawBytes(out => positions.foreach(i => out.writeString(values(i))))
        named && directBytes(encoder, schema, value).sameElements(expected) &&
          genericBytes(encoder, schema, value).sameElements(expected)
      }
  }

  checkTuple(2, xs => (xs(0), xs(1)))
  checkTuple(3, xs => (xs(0), xs(1), xs(2)))
  checkTuple(4, xs => (xs(0), xs(1), xs(2), xs(3)))
  checkTuple(5, xs => (xs(0), xs(1), xs(2), xs(3), xs(4)))

  property("reordered decimals use each named scale and write the unscaled integers in schema order") = {
    def decimal(scale: Int) = LogicalTypes.decimal(8, scale).addToSchema(Schema.create(Schema.Type.BYTES))
    val schema = Schema.createRecord("Tuple2", null, "scala", false, java.util.List.of(
      new Schema.Field("_2", decimal(4)), new Schema.Field("_1", decimal(2))))
    val write = Encoder[(BigDecimal, BigDecimal)]
    val read = Decoder[(BigDecimal, BigDecimal)]
    val unscaled = Gen.choose(-99999999, 99999999)
    forAll(unscaled, unscaled) { (a, b) =>
      val value = (BigDecimal(a, 2), BigDecimal(b, 4))
      val expected = rawBytes { out =>
        out.writeBytes(BigInt(b).toByteArray)
        out.writeBytes(BigInt(a).toByteArray)
      }
      genericBytes(write, schema, value).sameElements(expected) &&
        directBytes(write, schema, value).sameElements(expected) && direct(read, schema, expected) == value
    }
  }

  property("no branch order can give a flattened optional Left a single non-null branch") = {
    type OptionalLeft = Either[Option[Rejected], Shape]
    val branches = AvroSchema[OptionalLeft].getTypes.asScala.toList
    val layouts = branches.permutations.map(order => Schema.createUnion(order.asJava)).toVector
    val write = Encoder[OptionalLeft]
    val read = Decoder[OptionalLeft]
    def rejected(prepare: => Any): Boolean =
      Try(prepare).failed.toOption.exists(_.isInstanceOf[Avro4sConfigurationException])
    forAll(Gen.oneOf(layouts)) { schema =>
      rejected(write.encode(schema)) && rejected(write.directWriter(schema)) &&
        rejected(read.decode(schema)) && rejected(read.directReader(schema))
    }
  }

  private type Choice = Either[String, Shape]
  private val choices = AvroSchema[Choice]
  private val encoder = Encoder[Choice]
  private val decoder = Decoder[Choice]

  property("the wire tag identifies the named right alternative in either schema order") =
    forAll(text, arbitrary[Int], arbitrary[Boolean]) { (message, number, reverse) =>
      val types = choices.getTypes.asScala.toList
      val schema = if (reverse) Schema.createUnion((types.head :: types.tail.reverse).asJava) else choices
      val branches = schema.getTypes.asScala
      val values: List[Choice] = List(Left(message), Right(Circle(number)), Right(Square(number)))
      values.forall { value =>
        val expected = rawBytes { out =>
          value match {
            case Left(s) =>
              out.writeIndex(0)
              out.writeString(s)
            case Right(shape) =>
              val name = if (shape.isInstanceOf[Circle]) "Circle" else "Box"
              out.writeIndex(branches.indexWhere(_.getName == name))
              out.writeInt(number)
          }
        }
        genericBytes(encoder, schema, value).sameElements(expected) &&
          directBytes(encoder, schema, value).sameElements(expected) &&
          direct(decoder, schema, expected) == value
      }
    }

  property("a record with the right short name in a different namespace is rejected") =
    forAll(Gen.alphaLowerStr, arbitrary[Int]) { (suffix, n) =>
      val foreign = Schema.createRecord("Circle", null, "other" + suffix, false)
      foreign.setFields(java.util.List.of(new Schema.Field("radius", Schema.create(Schema.Type.INT))))
      val record = new GenericData.Record(foreign)
      record.put("radius", n)
      Try(decoder.decode(choices)(record)).failed.toOption.exists(_.isInstanceOf[Avro4sDecodingException])
    }

  property("wrapped derived codecs accept record branches and reject an extra primitive at any position") = {
    given Encoder[Shape] = Encoder.derived[Shape].contramap[Shape](identity)
    given Decoder[Shape] = Decoder.derived[Shape].map(identity)
    val wrappedEncoder = Encoder[Choice]
    val wrappedDecoder = Decoder[Choice]
    val primitive = Gen.oneOf(Schema.Type.LONG, Schema.Type.BOOLEAN, Schema.Type.INT, Schema.Type.BYTES)
    forAll(arbitrary[Int], primitive, Gen.choose(1, 3)) { (n, kind, slot) =>
      val value: Choice = Right(Square(n))
      val bytes = directBytes(wrappedEncoder, choices, value)
      val invalid = Schema.createUnion(choices.getTypes.asScala.toList.patch(slot, List(Schema.create(kind)), 0).asJava)
      def rejected(prepare: => Any): Boolean =
        Try(prepare).failed.toOption.exists(_.isInstanceOf[Avro4sConfigurationException])
      direct(wrappedDecoder, choices, bytes) == value && rejected(wrappedEncoder.encode(invalid)) &&
        rejected(wrappedEncoder.directWriter(invalid)) && rejected(wrappedDecoder.decode(invalid))
    }
  }

  property("ordinary two-branch unions keep their original tags and payloads") =
    forAll(text, arbitrary[Int]) { (s, n) =>
      val schema = Schema.createUnion(Schema.create(Schema.Type.STRING), Schema.create(Schema.Type.INT))
      val left = rawBytes { out => out.writeIndex(0); out.writeString(s) }
      val right = rawBytes { out => out.writeIndex(1); out.writeInt(n) }
      val write = Encoder[Either[String, Int]]
      val read = Decoder[Either[String, Int]]
      directBytes(write, schema, Left(s)).sameElements(left) && direct(read, schema, left) == Left(s) &&
        directBytes(write, schema, Right(n)).sameElements(right) && direct(read, schema, right) == Right(n)
    }

  property("generated Java enum constants select by full schema name despite overlapping symbols") = {
    import EitherJavaEnumTest.{OtherSpeed, Speed, given}
    val enumDecoder = Decoder[Either[OtherSpeed, Speed]]
    forAll(Gen.alphaLowerStr, Gen.oneOf("Fast", "Slow", "default$")) { (suffix, name) =>
      val other = Schema.createEnum(Pace.SCHEMA$.getName, null, "other" + suffix, Pace.SCHEMA$.getEnumSymbols)
      val decode = enumDecoder.decode(Schema.createUnion(other, Pace.SCHEMA$))
      val symbol = name.stripSuffix("$")
      val scalaName = if (symbol == "default") "Normal" else symbol
      decode(OldPace.valueOf(name)) == Right(Speed.valueOf(scalaName)) &&
        decode(Pace.valueOf(name)) == Right(Speed.valueOf(scalaName)) &&
        decode(new GenericData.EnumSymbol(other, symbol)) == Left(OtherSpeed.valueOf(scalaName))
    }
  }
}
