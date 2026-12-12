package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.ByteStringDecoder
import org.apache.avro.Schema
import org.apache.avro.generic.GenericFixed
import org.apache.avro.util.Utf8
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Try

object BufferRangeProperties extends Properties("ByteBuffer ranges") {
  private val bytes = Schema.create(Schema.Type.BYTES)
  private val decode = Decoder[Array[Byte]].decode(bytes)

  // Each interpretation starts at the same byte, with independent choices of
  // array offset, position, limit and backing storage.
  private def views(prefix: List[Byte], body: List[Byte], suffix: List[Byte])(test: ByteBuffer => Boolean): Boolean = {
    val data = (prefix ++ body ++ suffix).toArray
    val heap = ByteBuffer.wrap(data)
    val direct = ByteBuffer.allocateDirect(data.length).put(data).flip()
    val offset = prefix.size / 2
    val slice = heap.duplicate().position(offset).slice()
    List(heap, direct, slice, heap.asReadOnlyBuffer(), direct.asReadOnlyBuffer()).forall { buffer =>
      val start = prefix.size - (if (buffer eq slice) offset else 0)
      val end = start + body.size
      buffer.limit(end).position(start / 2).mark().position(start)
      test(buffer) && buffer.position() == start && buffer.limit() == end && buffer.reset().position() == start / 2
    }
  }

  property("copy only partial or inaccessible arrays and never consume the source") =
    forAll { (prefix: List[Byte], body: List[Byte], suffix: List[Byte]) =>
      views(prefix, body, suffix) { buffer =>
        val result = decode(buffer)
        val again = decode(buffer)
        val shared = buffer.hasArray && prefix.isEmpty && suffix.isEmpty
        result.toList == body && again.toList == body &&
          (if (shared) (result eq buffer.array()) && (result eq again) else result ne again) &&
          (Decoder[ByteBuffer].decode(bytes)(buffer) eq buffer) &&
          DefaultResolver(buffer, bytes).asInstanceOf[Array[Byte]].toList == body
      }
    }

  property("fixed encoding pads the visible range or rejects overflow without advancing the buffer") =
    forAll { (body: List[Byte], delta: Byte) =>
      val width = math.max(1, body.length + delta % 8)
      val schema = Schema.createFixed("Window", null, null, width)
      val encode = Encoder[ByteBuffer].encode(schema)
      views(List(1, 2, 3), body, List(4, 5)) { buffer =>
        val result = Try(encode(buffer).asInstanceOf[GenericFixed].bytes())
        if (body.length > width) result.failed.toOption.exists(_.isInstanceOf[ArrayIndexOutOfBoundsException])
        else result.toOption.exists(_.toList == body.padTo(width, 0.toByte))
      }
    }

  property("UTF-8 conversions exclude surrounding bytes and preserve embedded NULs") =
    forAll(Gen.listOf(Gen.oneOf("a", "ñ", "日", "😀", "\u0000")), Gen.choose(0, 12)) { (parts, n) =>
      val text = parts.mkString
      views(List.fill(n)((-1).toByte), text.getBytes(UTF_8).toList, List(-1)) { buffer =>
        Decoder[String].decode(bytes)(buffer) == text && ByteStringDecoder.decode(bytes)(buffer) == text &&
          Decoder[Utf8].decode(bytes)(buffer).toString == text &&
          Decoder[CharSequence].decode(bytes)(buffer).toString == text
      }
    }

  property("binary, JSON and data readers consume exactly the framed range") =
    forAll { (first: Int, rest: List[Int], prefix: List[Byte], suffix: List[Byte]) =>
      val values = first :: rest
      val schema = AvroSchema[Int]
      val formats = List(
        (AvroOutputStream.binary[Int], AvroInputStream.binary[Int]),
        (AvroOutputStream.json[Int], AvroInputStream.json[Int]),
        (AvroOutputStream.data[Int], AvroInputStream.data[Int])
      )
      formats.forall { (out, in) =>
        val sink = new ByteArrayOutputStream()
        val writer = out.to(sink).build()
        try writer.write(values) finally writer.close()
        views(prefix, sink.toByteArray.toList, suffix) { buffer =>
          val reader = in.from(buffer).build(schema, schema)
          try reader.iterator.toList == values finally reader.close()
        }
      }
    }
}
