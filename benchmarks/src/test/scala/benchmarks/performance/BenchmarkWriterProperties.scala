package benchmarks.performance

import com.sksamuel.avro4s.{AvroSchema, Decoder, DirectWriter, Encoder}
import org.apache.avro.io.{DecoderFactory, Encoder as AvroEncoder, EncoderFactory}
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream

object BenchmarkWriterProperties extends Properties("Benchmark writer equivalence") {
  import RecordCodecFixtures.{Flat, Nested, Wide}

  private val fractions = Gen.frequency(
    8 -> arbitrary[Long].map(java.lang.Double.longBitsToDouble),
    2 -> Gen.oneOf(0.0, -0.0, Double.NaN, Double.PositiveInfinity, Double.NegativeInfinity)
  )
  private val flats = for {
    n <- arbitrary[Int]
    total <- arbitrary[Long]
    fraction <- fractions
    flag <- arbitrary[Boolean]
  } yield Flat(n, total, fraction, flag)

  private val wides = Gen.listOfN(12, arbitrary[Long]).map { xs =>
    Wide(xs(0), xs(1), xs(2), xs(3), xs(4), xs(5), xs(6), xs(7), xs(8), xs(9), xs(10), xs(11))
  }
  private val flatMacro = PrimitiveWriter.derived[Flat]
  private val wideMacro = PrimitiveWriter.derived[Wide]
  private val flatWriter = Encoder[Flat].directWriter(AvroSchema[Flat])
  private val wideWriter = Encoder[Wide].directWriter(AvroSchema[Wide])
  private val nestedSchema = AvroSchema[Nested]
  private val nestedWriter = Encoder[Nested].directWriter(nestedSchema)
  private val nestedReader = Decoder[Nested].directReader(nestedSchema)

  private def binary(write: AvroEncoder => Unit): Array[Byte] = {
    val bytes = new ByteArrayOutputStream()
    val out = EncoderFactory.get().binaryEncoder(bytes, null)
    write(out)
    out.flush()
    bytes.toByteArray
  }

  private def reference(value: Flat): Array[Byte] = binary { out =>
    out.writeInt(value.number)
    out.writeLong(value.total)
    out.writeDouble(value.fraction)
    out.writeBoolean(value.enabled)
  }

  private def reference(value: Wide): Array[Byte] =
    binary(out => value.productIterator.foreach(n => out.writeLong(n.asInstanceOf[Long])))

  private def encode[T](writer: DirectWriter[T], value: T): Array[Byte] =
    binary(out => writer.write(value, out))

  property("specialized and derived mixed fields match Avro primitive writes") =
    forAll(flats) { value =>
      val expected = reference(value)
      encode(flatMacro, value).sameElements(expected) && encode(flatWriter, value).sameElements(expected)
    }

  property("the twelve-long fixture writes every field exactly once in order") =
    forAll(wides) { value =>
      val expected = reference(value)
      encode(wideMacro, value).sameElements(expected) && encode(wideWriter, value).sameElements(expected)
    }

  property("shared and distinct references both encode two full children followed by the wide record") =
    forAll(flats, wides) { (child, wide) =>
      val shared = Nested(child, child, wide)
      val separate = Nested(child.copy(), child.copy(), wide)
      val part = reference(child)
      val expected = part ++ part ++ reference(wide)
      val in = DecoderFactory.get().binaryDecoder(expected, null)
      val read = nestedReader.read(in)
      def sameValue(actual: Flat): Boolean =
        actual.number == child.number && actual.total == child.total && actual.enabled == child.enabled &&
          java.lang.Double.compare(actual.fraction, child.fraction) == 0
      (shared.left eq shared.right) && (separate.left ne separate.right) &&
        encode(nestedWriter, shared).sameElements(expected) &&
        encode(nestedWriter, separate).sameElements(expected) &&
        in.isEnd && sameValue(read.left) && sameValue(read.right) && read.wide == wide
    }
}
