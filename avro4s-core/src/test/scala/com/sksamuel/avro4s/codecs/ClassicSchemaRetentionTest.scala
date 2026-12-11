package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.DefaultAwareDatumReader
import org.apache.avro.Schema
import org.apache.avro.generic.{GenericData, GenericDatumReader}
import org.apache.avro.io.{DecoderFactory, ResolvingDecoder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/** Characterizes the unresolved Avro 1.12.2 classic resolver-cache retention without a GC timing test. */
class ClassicSchemaRetentionTest extends AnyFunSuite with Matchers {
  for (defaultAware <- List(false, true))
    test(s"classic resolver cache retains its recursive reader schema (default aware: $defaultAware)") {
      val schema = new Schema.Parser().parse(
        """{"type":"record","name":"Node","fields":[{"name":"value","type":"int"},{"name":"next","type":["null","Node"],"default":null}]}""")
      val reader = if (defaultAware) new DefaultAwareDatumReader[Any](schema, schema)
        else new GenericDatumReader[Any](schema, schema, new GenericData().setFastReaderEnabled(false))
      val bytes = Array[Byte](2, 0) // value = 1, next = null
      reader.getData.isFastReaderEnabled shouldBe false
      reader.read(null, DecoderFactory.get().binaryDecoder(bytes, null))

      val field = classOf[GenericDatumReader[?]].getDeclaredField("RESOLVER_CACHE")
      field.setAccessible(true)
      val cache = field.get(null).asInstanceOf[ThreadLocal[java.util.Map[Schema, java.util.Map[Schema, ResolvingDecoder]]]].get()
      try {
        val cachedResolver = cache.get(schema).get(schema)
        cachedResolver should not be null
        cachedResolver.configure(DecoderFactory.get().binaryDecoder(bytes, null))
        // The cache value owns this field-order action, whose recursive field leads
        // back to the weak-key schema. Weak keys alone cannot release that cycle.
        val fields = cachedResolver.readFieldOrder()
        fields(1).schema().getTypes.get(1) should be theSameInstanceAs schema
      } finally cache.remove(schema) // Do not leave this diagnostic's cycle in the test thread.
    }
}
