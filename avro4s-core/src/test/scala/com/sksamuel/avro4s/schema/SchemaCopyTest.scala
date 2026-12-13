package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.{LogicalTypes, Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericDatumReader, GenericRecord}
import org.apache.avro.io.DecoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import scala.jdk.CollectionConverters.*

object SchemaCopyTest {
  case class User(displayName: String = "fallback", @AvroName("streetName") street: String = "unknown")
  case class Event(id: Int, user: User = User("Ada", "A"),
                   users: List[User] = List(User("Grace", "B")),
                   byName: Map[String, Option[User]] = Map("mapKey" -> Some(User("Lin", "C")), "nullKey" -> None))

  // Resolve the schema's actual defaults with Avro after a JSON round trip.
  // Scala-level defaults could otherwise hide a missing or misnamed field.
  def oldRecord(schema: Schema): GenericRecord = {
    val reader = new Schema.Parser().parse(schema.toString)
    val writer = SchemaBuilder.record(reader.getFullName).fields().requiredInt("id").endRecord()
    val in = DecoderFactory.get().binaryDecoder(Array[Byte](2), null)
    new GenericDatumReader[GenericRecord](writer, reader).read(null, in)
  }
}

class SchemaCopyTest extends AnyFunSuite with Matchers {
  import SchemaCopyTest.*

  private def checkFields(row: GenericRecord, mapName: String): Unit = {
    def names(user: Any): (String, String) = {
      val record = user.asInstanceOf[GenericRecord]
      (record.get("display_name").toString, record.get("street_name").toString)
    }
    names(row.get("user")) shouldBe ("Ada", "A")
    names(row.get("users").asInstanceOf[java.util.List[?]].get(0)) shouldBe ("Grace", "B")
    val map = row.get(mapName).asInstanceOf[java.util.Map[?, ?]].asScala.iterator.map((k, v) => k.toString -> v).toMap
    names(map("mapKey")) shouldBe ("Lin", "C")
    map("nullKey") shouldBe null
  }

  test("field mapping updates defaults in records, arrays and nullable map values, leaving map keys alone") {
    val source = SchemaFor[Event]
    val before = source.schema.toString
    checkFields(oldRecord(source.withFieldMapper(SnakeCase).schema), "by_name")
    source.schema.toString shouldBe before
  }

  test("a mapped child used while deriving a parent keeps typed defaults and Avro names") {
    given SchemaFor[User] = SchemaFor.derived[User].withFieldMapper(SnakeCase)
    checkFields(oldRecord(AvroSchema[Event]), "byName")
  }

  test("a typed decoder reads mapped record defaults after Avro resolves an older writer") {
    val schema = SchemaFor[Event].withFieldMapper(SnakeCase).schema
    val row = oldRecord(schema)
    Decoder[Event].decode(schema)(row) shouldBe Event(1)
    Decoder[Event].strict.decode(row.getSchema)(row) shouldBe Event(1)
  }

  test("an old mapped writer with no metadata can be decoded with an explicit mapped reader") {
    val schema = SchemaFor[User].withFieldMapper(SnakeCase).schema
    val old = SchemaBuilder.record("User").fields().requiredString("street_name").requiredString("display_name").endRecord()
    val row = new org.apache.avro.generic.GenericData.Record(old)
    row.put("display_name", "Ada")
    row.put("street_name", "Broadway")
    Decoder[User].decode(schema)(row) shouldBe User("Ada", "Broadway")
    val bytes = com.sksamuel.avro4s.codecs.DirectDecodeSupport.binaryOf(old, row)
    val input = AvroInputStream.binary[User].from(bytes).build(old, schema)
    scala.util.Using.resource(input)(_.iterator.toList) shouldBe List(User("Ada", "Broadway"))
  }

  test("a custom mapper can exchange two names and survive a second transformation") {
    val swap = new FieldMapper {
      override def to(name: String): String = if (name == "displayName") "streetName" else "displayName"
    }
    val mapped = SchemaFor[User].withFieldMapper(swap)
    val user = User("Ada", "Main")
    for (schema <- List(mapped.schema, mapped.withFieldMapper(SnakeCase).schema)) {
      val row = Encoder[User].encode(schema)(user).asInstanceOf[GenericRecord]
      row.get(0).toString shouldBe "Ada"
      row.get(1).toString shouldBe "Main"
      Decoder[User].strict.decode(schema)(row) shouldBe user
    }
  }

  test("a custom converter can supply a default in a different order from the schema") {
    val user = SchemaBuilder.record("User").fields().requiredString("streetName").requiredString("displayName").endRecord()
    given SchemaFor[User] = SchemaFor[User](user, value => {
      val result = new java.util.LinkedHashMap[String, String]()
      result.put("displayName", "Dr " + value.displayName)
      result.put("streetName", value.street)
      result
    }).withFieldMapper(SnakeCase)
    val account = oldRecord(AvroSchema[Event]).get("user").asInstanceOf[GenericRecord]
    account.get("street_name").toString shouldBe "A"
    account.get("display_name").toString shouldBe "Dr Ada"
  }

  test("recursive references point to the copied record, including through arrays and unions") {
    val source = new Schema.Parser().parse(
      """{"type":"record","name":"Node","namespace":"original","fields":[
        |{"name":"nodeName","type":"string"},
        |{"name":"nextNode","type":["null","Node"],"default":null},
        |{"name":"children","type":{"type":"array","items":"Node"},"default":[]}]}""".stripMargin)
    for (copy <- copies(source)) {
      val next = if (copy.getField("node_name") != null) "next_node" else "nextNode"
      copy.getField(next).schema().getTypes.get(1) should be theSameInstanceAs copy
      copy.getField("children").schema().getElementType should be theSameInstanceAs copy
      new Schema.Parser().parse(copy.toString) shouldBe copy
    }
    source.getField("nextNode").schema().getTypes.get(1) should be theSameInstanceAs source
  }

  test("copies keep a non-first union default and distinguish missing from explicit null") {
    val source = new Schema.Parser().parse(
      """{"type":"record","name":"Root","fields":[
        |{"name":"id","type":"int"},
        |{"name":"choice","type":["string","int"],"default":77},
        |{"name":"empty","type":["null","string"],"default":null},
        |{"name":"money","type":["null","bytes"],"default":"ÿ"}]}""".stripMargin)
    for (copy <- copies(source)) {
      copy.getField("id").hasDefaultValue shouldBe false
      copy.getField("empty").hasDefaultValue shouldBe true
      val row = oldRecord(copy)
      row.get("choice") shouldBe Int.box(77)
      row.get("empty") shouldBe null
      row.get("money") shouldBe java.nio.ByteBuffer.wrap(Array[Byte](-1))
    }
  }

  private def copies(schema: Schema): List[Schema] =
    List(SchemaHelper.mapNames(schema, SnakeCase), SchemaHelper.overrideNamespace(schema, "other"),
      SchemaHelper.setError(schema))

  test("schema and field metadata survive mapping, namespace replacement and error conversion") {
    val fixed = LogicalTypes.decimal(8, 2).addToSchema(Schema.createFixed("Amount", "currency", "bank", 4))
    fixed.addAlias("PreviousAmount")
    fixed.addProp("unit", "EUR")
    val status = Schema.createEnum("Status", "state", "bank", java.util.List.of("A", "B"), "B")
    status.addAlias("PreviousStatus")
    status.addProp("comment", "states")
    val items = Schema.createMap(Schema.createArray(fixed))
    items.addProp("key", "account")
    items.getValueType.addProp("kind", "balances")
    val field = new Schema.Field("amounts", items, "fees", null, Schema.Field.Order.DESCENDING)
    field.addAlias("oldAmounts")
    field.addProp("group", "money")
    val source = Schema.createRecord("Root", "doc", "bank", false, java.util.List.of(field, new Schema.Field("state", status)))
    source.addAlias("OldRoot")
    source.addProp("format", "v1")
    for (copy <- copies(source)) {
      copy.getAliases shouldBe source.getAliases
      copy.getObjectProps shouldBe source.getObjectProps
      val amounts = copy.getField("amounts")
      amounts.aliases() shouldBe field.aliases()
      amounts.getObjectProps shouldBe field.getObjectProps
      amounts.order() shouldBe field.order()
      amounts.doc() shouldBe field.doc()
      amounts.schema().getProp("key") shouldBe "account"
      amounts.schema().getValueType.getProp("kind") shouldBe "balances"
      val amount = amounts.schema().getValueType.getElementType
      amount.getLogicalType shouldBe fixed.getLogicalType
      amount.getAliases shouldBe fixed.getAliases
      amount.getObjectProps shouldBe fixed.getObjectProps
      val state = copy.getField("state").schema()
      state.getEnumDefault shouldBe "B"
      state.getAliases shouldBe status.getAliases
      state.getObjectProps shouldBe status.getObjectProps
      state.getNamespace shouldBe copy.getNamespace
      amount.getNamespace shouldBe copy.getNamespace
      new Schema.Parser().parse(copy.toString) shouldBe copy
    }
    SchemaHelper.setError(source).isError shouldBe true
    source.isError shouldBe false
  }
}
