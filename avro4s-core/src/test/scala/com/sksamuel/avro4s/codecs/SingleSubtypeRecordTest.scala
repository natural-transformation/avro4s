package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.SingleSubtypeLayouts.*
import com.sksamuel.avro4s.codecs.SingleSubtypeModel.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericRecord}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import scala.jdk.CollectionConverters.*
import scala.util.Try

/**
  * Generic records with another schema than the one the decoder was prepared with. The expected
  * values are those of 5.5.0, and they are the same for both layouts of the prepared schema.
  */
class SingleSubtypeRecordTest extends AnyFunSuite with Matchers {

  private val created = schemaOf(Bare, "event")
  private val string = Schema.create(Schema.Type.STRING)
  private val nullSchema = Schema.create(Schema.Type.NULL)

  private def recordOf(name: String, namespace: String, extra: Boolean): Schema = {
    val fields = created.getFields.asScala.toList.map(f => new Schema.Field(f.name, f.schema))
    val more = if (extra) List(new Schema.Field("extra", string)) else Nil
    Schema.createRecord(name, null, namespace, false, (fields ++ more).asJava)
  }
  private val elsewhere = recordOf("Moved", "elsewhere", extra = false)
  private val wider = recordOf(created.getName, created.getNamespace, extra = true)

  private def event(schema: Schema): GenericData.Record = {
    val record = new GenericData.Record(schema)
    record.put("id", "a")
    record.put("amount", 7L)
    if (schema.getField("extra") != null) record.put("extra", "x")
    record
  }

  /** A Defaulted whose event has this schema and value. */
  private def holder(field: Option[(Schema, Any)]): GenericRecord = {
    val builder = SchemaBuilder.record("Defaulted").namespace("elsewhere").fields()
    field.foreach((schema, _) => builder.name("event").`type`(schema).noDefault())
    val record = new GenericData.Record(builder.requiredInt("tail").endRecord())
    field.foreach((_, value) => record.put("event", value))
    record.put("tail", 5)
    record
  }

  private val present = Defaulted(first, 5)
  private val fallback = Defaulted(Created("default", 0L), 5)

  private def decode(layout: Layout, policy: DecodingPolicy, record: GenericRecord): Try[Defaulted] = {
    val codecs = layout.defaulted
    Try(FromRecord[Defaulted](codecs.schema)(using codecs.decoder.withPolicy(policy)).from(record))
  }

  for ((name, layout) <- layouts) {
    test(s"$name reads a present event whatever its union and its record name") {
      val fields = List(
        created -> event(created),
        Schema.createUnion(created) -> event(created),
        Schema.createUnion(nullSchema, created) -> event(created),
        Schema.createUnion(created, nullSchema) -> event(created),
        elsewhere -> event(elsewhere),
        Schema.createUnion(elsewhere) -> event(elsewhere),
        wider -> event(wider),
        Schema.createUnion(wider) -> event(wider),
        Schema.createUnion(elsewhere, created) -> event(created))
      for (field <- fields; policy <- DecodingPolicy.values) withClue(s"$policy ${field._1}: ") {
        decode(layout, policy, holder(Some(field))).get shouldBe present
      }
    }

    test(s"$name replaces a null and an unreadable event as the policy says") {
      for (nullable <- List(Schema.createUnion(nullSchema, created), Schema.createUnion(created, nullSchema))) {
        val record = holder(Some(nullable -> null))
        decode(layout, DecodingPolicy.Compatible, record).get shouldBe fallback
        decode(layout, DecodingPolicy.RejectConfigurationErrors, record).get shouldBe fallback
        decode(layout, DecodingPolicy.Strict, record).failed.get shouldBe a[NullPointerException]
      }
      for (other <- List(string, Schema.createUnion(string), Schema.createUnion(string, Schema.create(Schema.Type.INT)))) {
        val record = holder(Some(other -> "x"))
        decode(layout, DecodingPolicy.Compatible, record).get shouldBe fallback
        decode(layout, DecodingPolicy.RejectConfigurationErrors, record).failed.get shouldBe an[Avro4sConfigurationException]
        decode(layout, DecodingPolicy.Strict, record).failed.get shouldBe an[Avro4sDecodingException]
      }
    }

    test(s"$name takes the default of a missing event under every policy") {
      for (policy <- DecodingPolicy.values) decode(layout, policy, holder(None)).get shouldBe fallback
      val envelope = layout.envelope
      val record = new GenericData.Record(SchemaBuilder.record("Envelope").fields().requiredInt("tail").endRecord())
      record.put("tail", 5)
      val error = intercept[Avro4sDecodingException](FromRecord[Envelope](envelope.schema)(using envelope.decoder).from(record))
      error.getMessage should include("\"event\"")
    }

    test(s"$name converts to a generic record that Avro accepts, and back") {
      val codecs = layout.envelope
      for (envelope <- envelopes) {
        val record = ToRecord[Envelope](codecs.schema)(using codecs.encoder).to(envelope)
        record.getSchema shouldBe codecs.schema
        // A generic value has no branch index. It is the record itself in both layouts.
        record.get("event").asInstanceOf[GenericRecord].getSchema shouldBe created
        GenericData.get.validate(codecs.schema, record) shouldBe true
        FromRecord[Envelope](codecs.schema)(using codecs.decoder).from(record) shouldBe envelope
      }
    }

    test(s"$name reads a generic record of either layout") {
      for (version <- List(Union, Bare); codecs = layout.envelope) {
        val record = new GenericData.Record(schemaOf(version, "envelope"))
        record.put("event", event(created))
        record.put("tail", 41)
        FromRecord[Envelope](codecs.schema)(using codecs.decoder).from(record) shouldBe envelopes.head
      }
    }
  }
}
