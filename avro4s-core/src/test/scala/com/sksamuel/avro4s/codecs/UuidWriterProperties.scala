package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.UuidText
import org.apache.avro.util.Utf8
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.US_ASCII
import java.util.{Locale, UUID}
import scala.util.{Try, Using}

object UuidWriterProperties extends Properties("UUID encoding and decoding") {
  import DirectDecodeSupport.{direct, rawBytes}
  import DirectEncodeFixtures.{directBufferedBytes, genericBytes}

  private val schema = AvroSchema[UUID]
  private val encoder = Encoder[UUID]
  private val writer = encoder.directWriter(schema)
  private val decoder = Decoder[UUID]
  private val decode = decoder.decode(schema)
  private val uuid = for {
    hi <- arbitrary[Long]
    lo <- arbitrary[Long]
  } yield new UUID(hi, lo)

  property("in-place formatting changes exactly the reserved region at any offset") =
    forAll(uuid, Gen.listOf(arbitrary[Byte]), Gen.listOf(arbitrary[Byte])) { (value, before, after) =>
      val bytes = before.toArray ++ Array.fill[Byte](36)(-1) ++ after.toArray
      UuidText.writeAscii(value, bytes, before.size)
      val canonical = value.toString.getBytes(US_ASCII)
      bytes.sameElements(before.toArray ++ canonical ++ after.toArray) &&
        UuidText.toAsciiBytes(value).sameElements(canonical)
    }

  property("a reused scratch buffer preserves adjacent fields through growth and reset") =
    forAll(uuid, uuid, Gen.choose(0, 2048), Gen.oneOf(1, 35, 36, 37, 64, 256)) { (a, b, offset, capacity) =>
      val out = new ScratchEncoder(math.max(1, capacity))
      val prefix = Array.tabulate[Byte](math.max(0, offset))(_.toByte)
      out.writeFixed(prefix)
      writer.write(a, out)
      writer.write(b, out)
      out.writeLong(a.getLeastSignificantBits)
      val expected = rawBytes { ref =>
        ref.writeFixed(prefix)
        ref.writeString(a.toString)
        ref.writeString(b.toString)
        ref.writeLong(a.getLeastSignificantBits)
      }
      val full = out.toByteArray
      out.reset()
      writer.write(b, out)
      val single = rawBytes(_.writeString(b.toString))
      full.sameElements(expected) && out.toByteArray.sameElements(single) &&
        directBufferedBytes(encoder, schema, b).sameElements(single) &&
        genericBytes(encoder, schema, b).sameElements(single)
    }

  property("a null UUID fails before writing a length or disturbing adjacent fields") =
    forAll(Gen.listOf(arbitrary[Byte]), uuid) { (before, next) =>
      val out = new ScratchEncoder(1)
      val prefix = before.toArray
      out.writeFixed(prefix)
      val failed = Try(writer.write(null, out)).failed.toOption
      writer.write(next, out)
      failed.exists(_.isInstanceOf[NullPointerException]) &&
        out.toByteArray.sameElements(prefix ++ rawBytes(_.writeString(next.toString)))
    }

  property("successive binary stream writes match Avro string framing and can be read back") =
    forAll(Gen.resize(20, Gen.listOf(uuid))) { values =>
      val bytes = new ByteArrayOutputStream()
      Using.resource(AvroOutputStream.binary(schema, encoder).to(bytes).build()) { stream =>
        values.foreach(stream.write)
      }
      val expected = rawBytes(out => values.foreach(value => out.writeString(value.toString)))
      val input = AvroInputStream.binary[UUID](using decoder).from(bytes.toByteArray).build(schema, schema)
      val actual = Using.resource(input)(_.iterator.toList)
      bytes.toByteArray.sameElements(expected) && actual == values
    }

  property("canonical, upper-case, abbreviated and damaged UUIDs agree with the JDK") =
    forAll(uuid, arbitrary[Int], Gen.choose(0, 15)) { (value, pos, digit) =>
      val text = value.toString
      val changed = text.updated(Math.floorMod(pos, text.length), '!')
      val short = Integer.toHexString(digit) + "-2-3-4-5"
      def result(f: => UUID) = Try(f).toEither.left.map(_.getClass)
      List(text, text.toUpperCase(Locale.ROOT), short, changed).forall { input =>
        val expected = result(UUID.fromString(input))
        val bytes = rawBytes(_.writeString(input))
        result(decode(new Utf8(input))) == expected && result(direct(decoder, schema, bytes)) == expected
      }
    }
}
