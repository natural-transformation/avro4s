package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.{CharSequenceDecoder, StringDecoder, UTF8Decoder, ZeroPaddedStringDecoder}
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.avro.util.Utf8
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Try

object TextDecodingProperties extends Properties("Text decoder compatibility") {
  import DirectDecodeSupport.*

  private val textParts = Gen.listOf(Gen.oneOf("a", "ñ", "漢", "😀", "\u0000", "\n", " "))
  private val string = Schema.create(Schema.Type.STRING)
  private val bytes = Schema.create(Schema.Type.BYTES)

  property("fixed width is measured in bytes and only the opt-in decoder drops trailing NULs") =
    forAll(textParts, Gen.choose(0, 20)) { (parts, padding) =>
      val text = parts.mkString
      val size = math.max(1, text.getBytes(UTF_8).length + padding)
      val schema = Schema.createFixed("Text", null, null, size)
      val encoded = write(Encoder[String], schema, text)
      val padded = java.util.Arrays.copyOf(text.getBytes(UTF_8), size)
      val expected = text.reverse.dropWhile(_ == 0).reverse
      encoded.sameElements(padded) &&
        generic(Decoder[String], schema, encoded) == new String(padded, UTF_8) &&
        direct(Decoder[String], schema, encoded) == new String(padded, UTF_8) &&
        generic(ZeroPaddedStringDecoder, schema, encoded) == expected &&
        direct(ZeroPaddedStringDecoder, schema, encoded) == expected
    }

  property("unpadding arbitrary binary input retains malformed UTF-8 replacement semantics and source bytes") =
    forAll { (head: Byte, tail: List[Byte], zeros: Byte) =>
      val raw = (head :: tail).toArray ++ Array.fill[Byte](Math.floorMod(zeros.toInt, 12))(0)
      val schema = Schema.createFixed("Raw", null, null, raw.length)
      val copy = raw.clone()
      val expected = new String(raw, UTF_8).reverse.dropWhile(_ == 0).reverse
      ZeroPaddedStringDecoder.decode(schema)(new GenericData.Fixed(schema, raw)) == expected &&
        raw.sameElements(copy)
    }

  property("non-fixed strings and all supported text representations retain genuine trailing NULs") =
    forAll(textParts) { parts =>
      val value = parts.mkString + "\u0000"
      val raw = value.getBytes(UTF_8)
      val fixed = Schema.createFixed("Input", null, null, raw.length)
      val inputs = List[Any](value, new Utf8(value), raw, ByteBuffer.wrap(raw), new GenericData.Fixed(fixed, raw))
      inputs.forall { input =>
        UTF8Decoder.decode(string)(input).toString == value && CharSequenceDecoder.decode(string)(input).toString == value
      } && List(string, bytes).forall { schema =>
        val data = write(Encoder[String], schema, value)
        generic(ZeroPaddedStringDecoder, schema, data) == value && direct(ZeroPaddedStringDecoder, schema, data) == value
      }
    }

  property("unsupported values report their type, decoder and offending value") =
    forAll { (n: Long, values: List[Boolean]) =>
      val inputs = List[Any](null, n, values, n.toDouble, values.toArray)
      List("UTF8Decoder" -> UTF8Decoder, "CharSequenceDecoder" -> CharSequenceDecoder,
        "StringDecoder" -> StringDecoder).forall { (name, decoder) =>
        inputs.forall { input =>
          val kind = if (input == null) "null" else input.getClass.getName
          Try(decoder.decode(string)(input)).failed.toOption.exists {
            case e: Avro4sDecodingException =>
              e.value == input && e.getMessage.contains(name) && e.getMessage.contains(kind)
            case _ => false
          }
        }
      }
    }
}
