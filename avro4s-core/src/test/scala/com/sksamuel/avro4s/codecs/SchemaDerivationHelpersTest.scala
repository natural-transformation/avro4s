package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.typeutils.{Annotations, Names}
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

/**
  * Pins the helpers that schema derivation uses without regexes or Scala wrappers.
  * Each helper must give exactly the result of the code it replaced.
  */
class SchemaDerivationHelpersTest extends AnyFunSuite with Matchers {

  // Names, namespaces and owners with every kind of character the old regexes handled.
  private val samples: Seq[String] = Seq(
    "", "Leaf", "Level6", "com.sksamuel.avro4s.codecs", "Weird-Name", "weird-ns.sub$x",
    "Gen__Int_String", "a b\tc", "ÄÖÜ", "名前", "emoji😀end", "lone\uD800surrogate",
    "com.foo.<local Bar>", "com.foo.<local Bar>.<local Baz>.Qux", "com.foo.<local Bar",
    "com.foo<local Bar>", ".<local >", "x.<local a\nb>.y", "x.<local a>b>", "pkg.package",
    "a.<local x>.package", "...", "_._", "0123", "a$b$"
  )

  test("sanitizeName matches replaceAll(\"[^a-zA-Z0-9_]\", \"\")") {
    samples.foreach { s =>
      Names.sanitizeName(s) shouldBe s.replaceAll("[^a-zA-Z0-9_]", "")
    }
  }

  test("sanitizeNamespace matches replaceAll(\"[^a-zA-Z0-9_.]\", \"\")") {
    samples.foreach { s =>
      Names.sanitizeNamespace(s) shouldBe s.replaceAll("[^a-zA-Z0-9_.]", "")
    }
  }

  test("stripLocalOwner matches replaceAll(\"\\\\.<local .*?>\", \"\")") {
    samples.foreach { s =>
      Names.stripLocalOwner(s) shouldBe s.replaceAll("\\.<local .*?>", "")
    }
  }

  test("valid names are returned without a copy") {
    val name = "Valid_Name1"
    (Names.sanitizeName(name) eq name) shouldBe true
    val namespace = "com.example.valid"
    (Names.sanitizeNamespace(namespace) eq namespace) shouldBe true
  }

  test("empty annotations give empty results") {
    val annos = Annotations(Nil)
    annos.name shouldBe None
    annos.namespace shouldBe None
    annos.aliases shouldBe Nil
    annos.props shouldBe Map.empty
    annos.doc shouldBe None
    annos.transient shouldBe false
    annos.transientUseDefault shouldBe false
    annos.nodefault shouldBe false
    annos.noDefault shouldBe false
    annos.erased shouldBe false
    annos.error shouldBe false
    annos.fixed shouldBe None
    annos.sortPriority shouldBe None
    annos.enumDefault shouldBe None
  }

  test("annotations are read as before") {
    val annos = new Annotations(
      Seq(AvroName("n"), AvroDoc("d"), AvroAlias("a1"), AvroAlias("  "), AvroAlias("a2"),
        AvroProp("k", "v"), new AvroTransient(true), AvroNoDefault(), AvroErasedName(),
        AvroError(), AvroFixed(4), AvroUnionPosition(3), AvroEnumDefault("E")),
      Seq(AvroNamespace("inherited")))
    annos.name shouldBe Some("n")
    annos.namespace shouldBe Some("inherited")
    annos.aliases shouldBe Seq("a1", "a2")
    annos.props shouldBe Map("k" -> "v")
    annos.doc shouldBe Some("d")
    annos.transient shouldBe true
    annos.transientUseDefault shouldBe true
    annos.nodefault shouldBe true
    annos.noDefault shouldBe true
    annos.erased shouldBe true
    annos.error shouldBe true
    annos.fixed shouldBe Some(4)
    annos.sortPriority shouldBe Some(999999f - 3)
    annos.enumDefault shouldBe Some("E")
  }

  test("an own namespace wins over an inherited one") {
    new Annotations(Seq(AvroNamespace("own")), Seq(AvroNamespace("inherited"))).namespace shouldBe Some("own")
    new Annotations(Nil, Seq(AvroNamespace("inherited"))).namespace shouldBe Some("inherited")
    new Annotations(Seq(AvroDoc("d")), Nil).namespace shouldBe None
  }

  test("sort priority prefers @AvroSortPriority over @AvroUnionPosition") {
    new Annotations(Seq(AvroUnionPosition(1), AvroSortPriority(2f))).sortPriority shouldBe Some(2f)
  }

  test("createSafeUnion flattens nested unions and puts the first null first") {
    val int = Schema.create(Schema.Type.INT)
    val string = Schema.create(Schema.Type.STRING)
    val nul = Schema.create(Schema.Type.NULL)
    val nested = Schema.createUnion(string, nul)
    SchemaHelper.createSafeUnion(int, nested).toString shouldBe """["null","int","string"]"""
    SchemaHelper.createSafeUnion(int, string).toString shouldBe """["int","string"]"""
  }

  test("moveNullToHead keeps the order of the other types and returns non-null unions as they are") {
    val int = Schema.create(Schema.Type.INT)
    val string = Schema.create(Schema.Type.STRING)
    val nul = Schema.create(Schema.Type.NULL)
    val union = Schema.createUnion(int, string, nul)
    val moved = SchemaHelper.moveNullToHead(union)
    moved.toString shouldBe """["null","int","string"]"""
    (moved eq union) shouldBe false
    union.toString shouldBe """["int","string","null"]"""
    val alreadyFirst = Schema.createUnion(nul, int)
    val copy = SchemaHelper.moveNullToHead(alreadyFirst)
    copy shouldBe alreadyFirst
    (copy eq alreadyFirst) shouldBe false
    val noNull = Schema.createUnion(int, string)
    (SchemaHelper.moveNullToHead(noNull) eq noNull) shouldBe true
    intercept[Avro4sConfigurationException](SchemaHelper.moveNullToHead(int))
  }
}
