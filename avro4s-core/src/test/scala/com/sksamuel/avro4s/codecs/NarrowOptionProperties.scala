package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes, write}
import com.sksamuel.avro4s.encoders.OptionEncoder
import org.apache.avro.Schema
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream
import scala.util.{Try, Using}

object NarrowOptionProperties extends Properties("Optional byte and short") {
  case class Reading(b: Option[Byte], s: Option[Short])
  case class Defaults(b: Option[Byte] = Some(-1), s: Option[Short] = Some(300))

  private def check[T: Encoder: Decoder](value: Option[T], widen: T => Int, schema: Schema): Boolean = {
    val encoder = Encoder[Option[T]]
    val decoder = Decoder[Option[T]].strict
    val expected = rawBytes { out =>
      out.writeIndex(schema.getIndexNamed(if (value.isDefined) "int" else "null"))
      value.foreach(n => out.writeInt(widen(n)))
    }
    val datum = encoder.encode(schema)(value)
    val boxed = value match {
      case Some(v) => datum.isInstanceOf[java.lang.Integer] && datum == Int.box(widen(v))
      case None => datum == null
    }
    boxed && write(encoder, schema, value).sameElements(expected) &&
      rawBytes(encoder.directWriter(schema).write(value, _)).sameElements(expected) &&
      direct(decoder, schema, expected) == value && generic(decoder, schema, expected) == value
  }

  private val int = Schema.create(Schema.Type.INT)
  private val nul = Schema.create(Schema.Type.NULL)
  private val schemas = List(Schema.createUnion(nul, int), Schema.createUnion(int, nul),
    Schema.createUnion(Schema.create(Schema.Type.STRING), nul, int))

  property("both union orders and additional branches select the int by name") =
    forAll(arbitrary[Byte], arbitrary[Short]) { (b, s) =>
      schemas.forall { schema =>
        check[Byte](Some(b), _.toInt, schema) && check[Short](Some(s), _.toInt, schema) &&
          check[Byte](None, _.toInt, schema) && check[Short](None, _.toInt, schema)
      }
    }

  property("nested option elements in lists and maps use the same bytes as optional ints") = {
    type Narrow = Map[String, List[Option[Short]]]
    type Wide = Map[String, List[Option[Int]]]
    val schema = AvroSchema[Narrow]
    val writer = Encoder[Narrow].directWriter(schema)
    val reader = Decoder[Narrow].strict
    forAll(Gen.listOf(Gen.option(arbitrary[Short]))) { values =>
      val row = Map("values" -> values)
      val widened = Map("values" -> values.map(_.map(_.toInt)))
      val expected = write(Encoder[Wide], schema, widened)
      rawBytes(writer.write(row, _)).sameElements(expected) &&
        direct(reader, schema, expected) == row && generic(reader, schema, expected) == row
    }
  }

  private def streams[T: Encoder: Decoder: SchemaFor](rows: List[T]): Boolean = {
    val schema = AvroSchema[T]
    List(AvroFormat.Binary, AvroFormat.Data, AvroFormat.Json).forall { format =>
      val bytes = new ByteArrayOutputStream()
      val out = format match {
        case AvroFormat.Binary => AvroOutputStream.binary[T]
        case AvroFormat.Data => AvroOutputStream.data[T]
        case AvroFormat.Json => AvroOutputStream.json[T]
      }
      Using.resource(out.to(bytes).build())(_.write(rows))
      val in = format match {
        case AvroFormat.Binary => AvroInputStream.binary[T]
        case AvroFormat.Data => AvroInputStream.data[T]
        case AvroFormat.Json => AvroInputStream.json[T]
      }
      Using.resource(in.from(bytes.toByteArray).build(schema, schema))(_.iterator.toList) == rows
    }
  }

  property("binary, data-file and JSON streams preserve present values and explicit nulls with or without defaults") =
    forAll(Gen.option(arbitrary[Byte]), Gen.option(arbitrary[Short])) { (b, s) =>
      streams(List(Reading(b, s), Reading(None, None), Reading(Some(Byte.MinValue), Some(Short.MaxValue)))) &&
        streams(List(Defaults(b, s), Defaults(None, None), Defaults(Some(Byte.MaxValue), Some(Short.MinValue))))
    }

  property("scalar boxes, custom encoders and incompatible schemas keep their contracts") = {
    val schema = AvroSchema[Option[Short]]
    val custom = new OptionEncoder(Encoder[Short](n => Int.box(n.toInt + 1)))
    val boxed = new OptionEncoder(Encoder[Short](n => Short.box(n)))
    val incompatible = Schema.createUnion(nul, Schema.create(Schema.Type.LONG))
    val standard = Encoder[Option[Short]]
    forAll { (b: Byte, s: Short) =>
      val expected = rawBytes { out =>
        out.writeIndex(1)
        out.writeInt(s.toInt + 1)
      }
      Encoder[Byte].encode(int)(b).isInstanceOf[java.lang.Byte] &&
        Encoder[Short].encode(int)(s).isInstanceOf[java.lang.Short] &&
        boxed.encode(schema)(Some(s)).isInstanceOf[java.lang.Short] &&
        write(custom, schema, Some(s)).sameElements(expected) &&
        rawBytes(custom.directWriter(schema).write(Some(s), _)).sameElements(expected) &&
        Try(write(standard, incompatible, Some(s))).isFailure &&
        Try(rawBytes(standard.directWriter(incompatible).write(Some(s), _))).isFailure
    }
  }
}
