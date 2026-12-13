package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.codecs.DirectDecodeSupport
import org.apache.avro.Schema
import org.apache.avro.generic.GenericRecord
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll

import java.nio.ByteBuffer
import java.util.{List as JList, Map as JMap}

object SchemaCopyProperties extends Properties("Schema copies") {
  import SchemaCopyTest.*

  private val user = AvroSchema[User]
  private val text = Gen.oneOf(Gen.alphaNumStr, Gen.oneOf("", "東京", "Å", "a\u0000b"))
  private def root(field: Schema.Field): Schema =
    Schema.createRecord("Root", null, "original", false, JList.of(new Schema.Field("id", Schema.create(Schema.Type.INT)), field))

  property("old records receive nested mapped defaults and retain arbitrary map keys") =
    forAll(text, text, text) { (suffix, display, street) =>
      val key = "mapKey" + suffix
      val value = JMap.of(key, JList.of(JMap.of("streetName", street, "displayName", display)))
      val source = root(new Schema.Field("byName", Schema.createMap(Schema.createArray(user)), null, value))
      val record = oldRecord(SchemaHelper.mapNames(source, SnakeCase))
      val entry = record.get("by_name").asInstanceOf[JMap[?, ?]].entrySet().iterator().next()
      val person = entry.getValue.asInstanceOf[JList[GenericRecord]].get(0)
      entry.getKey.toString == key && person.get("display_name").toString == display &&
        person.get("street_name").toString == street
    }

  property("mapped fields keep the supplied values on generic and direct reads and writes") =
    forAll(text, text) { (display, street) =>
      val value = User(display, street)
      val expected = DirectDecodeSupport.rawBytes { out =>
        out.writeString(display)
        out.writeString(street)
      }
      List(SnakeCase, PascalCase).forall { mapper =>
        val schema = new Schema.Parser().parse(SchemaFor[User].withFieldMapper(mapper).schema.toString)
        val writer = Encoder[User]
        val reader = Decoder[User].strict
        DirectDecodeSupport.write(writer, schema, value).sameElements(expected) &&
          DirectDecodeSupport.rawBytes(writer.directWriter(schema).write(value, _)).sameElements(expected) &&
          DirectDecodeSupport.generic(reader, schema, expected) == value &&
          DirectDecodeSupport.direct(reader, schema, expected) == value
      }
    }

  private val payment = SchemaFor[Payment].withFieldMapper(SnakeCase)
  property("mapped sealed defaults choose their named sibling regardless of its position") =
    forAll(text) { number =>
      List[Payment](GiftCard(number), RequiredCard(number)).forall { value =>
        val default = payment.convertedDefault(value, payment.schema).asInstanceOf[CustomUnionDefault]
        default.value.get("card_number") == number && !default.value.containsKey("cardNumber")
      }
    }

  private val readings = SchemaFor[Map[String, List[Option[Reading]]]].withFieldMapper(SnakeCase)
  property("mapped child defaults preserve typed records and numeric leaves through maps, lists and options") =
    forAll(text, Gen.choose(Int.MinValue, Int.MaxValue), Gen.choose(Int.MinValue, Int.MaxValue)) { (key, n, bits) =>
      val ratio = java.lang.Float.intBitsToFloat(bits)
      val entries = Map(key -> List(Some(Reading(n.toLong, ratio)), None))
      val result = readings.convertedDefault(entries, readings.schema).asInstanceOf[JMap[String, JList[AnyRef]]]
      val row = result.get(key)
      val record = row.get(0).asInstanceOf[CustomUnionDefault]
      val count = record.value.get("sample_count")
      val sample = record.value.get("sample_ratio")
      count.isInstanceOf[Long] && count == n.toLong && sample.isInstanceOf[Float] &&
        java.lang.Float.floatToRawIntBits(sample.asInstanceOf[Float]) == bits &&
        row.get(1) == org.apache.avro.JsonProperties.NULL_VALUE
    }

  property("binary defaults on later union branches survive every transformation") =
    forAll { (bytes: Array[Byte]) =>
      val union = Schema.createUnion(Schema.create(Schema.Type.NULL), Schema.create(Schema.Type.BYTES))
      val source = root(new Schema.Field("money", union, null, bytes))
      val copies = List(SchemaHelper.mapNames(source, SnakeCase),
        SchemaHelper.overrideNamespace(source, "other"), SchemaHelper.setError(source))
      copies.forall(s => oldRecord(s).get("money") == ByteBuffer.wrap(bytes))
    }
}
