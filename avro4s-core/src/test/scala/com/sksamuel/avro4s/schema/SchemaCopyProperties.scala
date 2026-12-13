package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.SchemaHelper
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

  property("binary defaults on later union branches survive every transformation") =
    forAll { (bytes: Array[Byte]) =>
      val union = Schema.createUnion(Schema.create(Schema.Type.NULL), Schema.create(Schema.Type.BYTES))
      val source = root(new Schema.Field("money", union, null, bytes))
      val copies = List(SchemaHelper.mapNames(source, SnakeCase),
        SchemaHelper.overrideNamespace(source, "other"), SchemaHelper.setError(source))
      copies.forall(s => oldRecord(s).get("money") == ByteBuffer.wrap(bytes))
    }
}
