package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.AvroSchemaMerge
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

object SchemaApiProperties extends Properties("Existing schema APIs") {
  @AvroName("Customer") @AvroNamespace("migration") @AvroProp("source", "legacy")
  case class CustomerV1(@AvroName("display_name") @AvroDoc("Preferred name") name: String, id: Int)

  private val customer = new Schema.Parser().parse(AvroSchema[CustomerV1].toString)
  private val format = RecordFormat[CustomerV1](customer)(using ToRecord[CustomerV1](customer), FromRecord[CustomerV1](customer))
  private val values = for {
    name <- Gen.oneOf(Gen.alphaNumStr, Gen.oneOf("", "👋", "東京", "a\u0000b"))
    id <- Gen.choose(Int.MinValue, Int.MaxValue)
  } yield CustomerV1(name, id)

  property("record wrappers retain generated names and do not overwrite a previous record") =
    forAll(values, values) { (first, second) =>
      val before = format.to(first)
      val after = format.to(second)
      customer.getFullName == "migration.Customer" && customer.getProp("source") == "legacy" &&
        customer.getField("display_name").doc() == "Preferred name" &&
        before.get("display_name").toString == first.name && before.get("id") == first.id &&
        format.from(after) == second && format.from(before) == first
    }

  property("serialized wrappers reprepare both directions after being used") = forAll(values, values) { (a, b) =>
    val initialized = format.from(format.to(a))
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(format))
    val copy = Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray))) {
      _.readObject().asInstanceOf[RecordFormat[CustomerV1]]
    }
    initialized == a && copy.from(copy.to(b)) == b && copy.from(format.to(a)) == a
  }

  private val word = Gen.nonEmptyListOf(Gen.alphaLowerChar).map(_.mkString)
  property("field mapping descends through collections without changing the source record") =
    forAll(word, word, Gen.choose(0, 1000)) { (first, last, default) =>
      val field = first + last.capitalize
      val record = SchemaBuilder.record("Leaf").fields().name(field).`type`().intType().intDefault(default).endRecord()
      val source = Schema.createMap(Schema.createArray(record))
      def mapped(mapper: FieldMapper, key: String): Boolean = {
        val sf = SchemaFor[Map[String, List[Record]]](source).withFieldMapper(mapper)
        val leaf = new Schema.Parser().parse(sf.schema.toString).getValueType.getElementType
        leaf.getFields.size() == 1 && leaf.getField(key).defaultVal() == Int.box(default)
      }
      mapped(SnakeCase, first + "_" + last) && mapped(PascalCase, field.capitalize) &&
        mapped(DefaultFieldMapper, field) && record.getFields.get(0).name() == field
    }

  property("merging record variants deduplicates primitive branches and preserves a supplied default") =
    forAll { (n: Int, reverse: Boolean) =>
      val original = SchemaBuilder.record("A").fields().name("field").`type`().intType().intDefault(n).endRecord()
      val changed = SchemaBuilder.record("B").fields().requiredString("field").endRecord()
      val variants = if (reverse) List(changed, original, changed) else List(original, original, changed)
      val schema = AvroSchemaMerge("Combined", "migration", variants)
      val field = new Schema.Parser().parse(schema.toString).getField("field")
      val kinds = field.schema().getTypes.asScala.map(_.getType).toList
      kinds == List(Schema.Type.INT, Schema.Type.STRING, Schema.Type.NULL) &&
        field.defaultVal() == Int.box(n) &&
        Try(AvroSchemaMerge("Invalid", "migration", variants :+ AvroSchema[Long]))
          .failed.toOption.exists(_.isInstanceOf[IllegalArgumentException])
    }
}
