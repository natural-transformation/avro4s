package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroTypeException, Schema, SchemaParseException}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.time.{Instant, LocalDate, LocalDateTime}
import java.util.UUID

/**
  * Types for the schema derivation differential test.
  * They cover names, namespaces, annotations, defaults, generics,
  * sealed traits, collections and logical types.
  */
object SchemaDerivationAllocationFixtures {
  case class Plain(i: Int, l: Long, s: String, b: Boolean, d: Double, f: Float, sh: Short, by: Byte)
  case class Small(x: Int, y: String)
  case class Nested(a: Small, b: Small, c: Option[Small])
  case class Collections(xs: List[Int], ys: Vector[String], zs: Set[Long], m: Map[String, Small],
                         bytes: Array[Byte], seq: Seq[Small], arr: Array[String])
  case class Options(a: Option[String], b: Option[Small] = None, c: Option[Int] = Some(3),
                     d: Option[Either[String, Int]], e: Option[String] = Some("e"))
  case class Defaults(i: Int = 1, s: String = "x", l: List[String] = List("a", "b"),
                      m: Map[String, Int] = Map("k" -> 1), d: Double = 1.5, f: Float = 2.5f,
                      lo: Long = 7L, b: Boolean = true, bd: BigDecimal = BigDecimal("1.23"),
                      p: Small = Small(4, "z"), n: String = null,
                      u: UUID = UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),
                      t: Instant = Instant.EPOCH)
  case class Logical(u: UUID, t: Instant, d: LocalDate, dt: LocalDateTime, bd: BigDecimal,
                     ts: java.sql.Timestamp)

  @AvroName("Renamed") @AvroNamespace("custom.ns") @AvroDoc("record doc")
  @AvroAlias("OldName") @AvroProp("rk", "rv")
  case class Annotated(@AvroName("renamedField") @AvroDoc("field doc") @AvroAlias("oldField")
                       @AvroProp("fk", "fv") a: String,
                       @AvroTransient t: Int = 0,
                       @AvroFixed(8) fx: String,
                       @AvroNamespace("field.ns") inner: Small,
                       @AvroNoDefault nd: Int = 5,
                       @AvroError er: Small,
                       @AvroAlias(" ") blankAlias: Int)

  @AvroError case class Failure(msg: String)
  @AvroErasedName case class Erased[T](value: T)
  case class Gen[A, B](a: A, b: B)
  @AvroName("NamedArg") case class Arg(v: Int)
  case class Generics(g: Gen[Int, String], e: Erased[Long], gg: Gen[Small, Option[Int]], ga: Gen[Arg, Long])

  sealed trait Color
  case object Red extends Color
  case object Green extends Color
  @AvroSortPriority(5) case object Blue extends Color

  sealed trait Shape
  case class Circle(r: Double) extends Shape
  case class Square(side: Double) extends Shape
  @AvroNamespace("shapes.ns") case class Triangle(a: Double) extends Shape

  sealed trait Prioritised
  @AvroUnionPosition(1) case class PFirst(a: Int) extends Prioritised
  @AvroUnionPosition(0) case class PSecond(b: Int) extends Prioritised

  case class Unions(c: Color, s: Shape, os: Option[Shape], e: Either[String, Small],
                    dc: Color = Green, op: Option[Prioritised] = None)
  case class Tuples(a: (Int, String), b: (String, Small, Long))
  case class `Weird-Name`(oddField: Int)
  case class Wrapper(w: `Weird-Name`)
  case class IllegalField(`odd-field`: Int)
  @AvroNamespace("weird-ns.sub$x") case class WeirdNamespace(a: Int)

  @AvroEnumDefault("Beta") sealed trait Stage
  case object Alpha extends Stage
  case object Beta extends Stage
  case class HasStage(stage: Stage, other: Stage = Alpha)

  // An enum whose full name is a primitive type name. Avro rejects it.
  @AvroNamespace("") sealed trait int
  case object One extends int

  // A custom union, written with null last.
  class Custom
  val customUnion: Schema = Schema.createUnion(Schema.create(Schema.Type.STRING), Schema.create(Schema.Type.NULL))
  given SchemaFor[Custom] = SchemaFor[Custom](customUnion)
  case class HasCustom(c: Custom)
}

/**
  * Differential test for schema derivation.
  *
  * Expectations predate the allocation work, except the repaired decimal
  * default (1.23 at scale 2 is the byte 123, represented by "{").
  * The derived schema must stay byte-for-byte the same JSON.
  * Each derived summon sits in its own test body; the compiler expands the
  * whole derivation inline at every summon.
  */
class SchemaDerivationAllocationTest extends AnyFunSuite with Matchers {
  import SchemaDerivationAllocationFixtures.{given, *}

  private def check(label: String, schema: Schema, expected: String): Unit =
    withClue(label) {
      schema.toString shouldBe expected
      // A second render must be the same: the schema graph is not mutated by rendering.
      schema.toString(true) shouldBe new Schema.Parser().setValidateDefaults(false).parse(expected).toString(true)
    }

  test("plain record") {
    check("Plain", SchemaFor[Plain].schema, EXPECTED_Plain)
  }

  test("nested records") {
    check("Nested", SchemaFor[Nested].schema, EXPECTED_Nested)
  }

  test("collections") {
    check("Collections", SchemaFor[Collections].schema, EXPECTED_Collections)
  }

  test("options") {
    check("Options", SchemaFor[Options].schema, EXPECTED_Options)
  }

  test("defaults") {
    check("Defaults", SchemaFor[Defaults].schema, EXPECTED_Defaults)
  }

  test("logical types") {
    check("Logical", SchemaFor[Logical].schema, EXPECTED_Logical)
  }

  test("annotations") {
    check("Annotated", SchemaFor[Annotated].schema, EXPECTED_Annotated)
  }

  test("error record") {
    check("Failure", SchemaFor[Failure].schema, EXPECTED_Failure)
  }

  test("generics and erased names") {
    check("Generics", SchemaFor[Generics].schema, EXPECTED_Generics)
  }

  test("sealed trait enum") {
    check("Color", SchemaFor[Color].schema, EXPECTED_Color)
  }

  test("sealed trait union") {
    check("Shape", SchemaFor[Shape].schema, EXPECTED_Shape)
  }

  test("unions inside a record") {
    check("Unions", SchemaFor[Unions].schema, EXPECTED_Unions)
  }

  test("tuples") {
    check("Tuples", SchemaFor[Tuples].schema, EXPECTED_Tuples)
  }

  test("names with characters that are not allowed in Avro") {
    check("Wrapper", SchemaFor[Wrapper].schema, EXPECTED_Wrapper)
  }

  test("an illegal field name fails during derivation") {
    val e = intercept[SchemaParseException](SchemaFor[IllegalField].schema)
    e.getMessage shouldBe "Illegal character in: odd-field"
  }

  test("local classes drop the <local ...> part of the namespace") {
    case class LocalThing(a: Int, b: Small)
    check("LocalThing", SchemaFor[LocalThing].schema, EXPECTED_LocalThing)
  }

  test("classes in a package object drop the .package suffix") {
    check("Sigma", SchemaFor[com.sksamuel.avro4s.schema.Sigma].schema, EXPECTED_Sigma)
  }

  test("invalid characters are removed from an annotated namespace") {
    check("WeirdNamespace", SchemaFor[WeirdNamespace].schema, EXPECTED_WeirdNamespace)
  }

  test("sealed trait enum with a default symbol") {
    check("HasStage", SchemaFor[HasStage].schema, EXPECTED_HasStage)
  }

  test("an enum named like a primitive type is rejected as before") {
    val e = intercept[AvroTypeException](SchemaFor[int].schema)
    e.getMessage shouldBe "Schemas may not be named after primitives: int"
  }

  test("a union field without a default gets a reordered copy with null first") {
    val field = SchemaFor[HasCustom].schema.getField("c").schema()
    field.toString shouldBe """["null","string"]"""
    (field eq customUnion) shouldBe false
    // The custom union itself is not changed.
    customUnion.toString shouldBe """["string","null"]"""
  }

  test("exported schema equals the raw schema") {
    AvroSchema[Nested].toString shouldBe EXPECTED_Nested
  }

  test("each derivation builds its own nested record schemas") {
    // Today every nested record is derived again where it is used.
    // The two Small fields hold equal but distinct Schema objects.
    val schema = SchemaFor[Nested].schema
    val a = schema.getField("a").schema()
    val b = schema.getField("b").schema()
    a shouldBe b
    (a eq b) shouldBe false
  }

  test("conflicting named definitions are still rejected on export") {
    val e = intercept[SchemaParseException](AvroSchema[ConflictHolder])
    e.getMessage shouldBe "Can't redefine: conflict.Small"
  }

  private val EXPECTED_Plain =
    """{"type":"record","name":"Plain","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"i","type":"int"},{"name":"l","type":"long"},{"name":"s","type":"string"},{"name":"b","type":"boolean"},{"name":"d","type":"double"},{"name":"f","type":"float"},{"name":"sh","type":"int"},{"name":"by","type":"int"}]}"""
  private val EXPECTED_Nested =
    """{"type":"record","name":"Nested","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"a","type":{"type":"record","name":"Small","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]}},{"name":"b","type":"Small"},{"name":"c","type":["null","Small"]}]}"""
  private val EXPECTED_Collections =
    """{"type":"record","name":"Collections","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"xs","type":{"type":"array","items":"int"}},{"name":"ys","type":{"type":"array","items":"string"}},{"name":"zs","type":{"type":"array","items":"long"}},{"name":"m","type":{"type":"map","values":{"type":"record","name":"Small","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]}}},{"name":"bytes","type":"bytes"},{"name":"seq","type":{"type":"array","items":"Small"}},{"name":"arr","type":{"type":"array","items":"string"}}]}"""
  private val EXPECTED_Options =
    """{"type":"record","name":"Options","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"a","type":["null","string"]},{"name":"b","type":["null",{"type":"record","name":"Small","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]}],"default":null},{"name":"c","type":["int","null"],"default":3},{"name":"d","type":["null","string","int"]},{"name":"e","type":["string","null"],"default":"e"}]}"""
  private val EXPECTED_Defaults =
    """{"type":"record","name":"Defaults","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"i","type":"int","default":1},{"name":"s","type":"string","default":"x"},{"name":"l","type":{"type":"array","items":"string"},"default":["a","b"]},{"name":"m","type":{"type":"map","values":"int"},"default":{"k":1}},{"name":"d","type":"double","default":1.5},{"name":"f","type":"float","default":2.5},{"name":"lo","type":"long","default":7},{"name":"b","type":"boolean","default":true},{"name":"bd","type":{"type":"bytes","logicalType":"decimal","precision":8,"scale":2},"default":"{"},{"name":"p","type":{"type":"record","name":"Small","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]},"default":{"x":4,"y":"z"}},{"name":"n","type":"string"},{"name":"u","type":{"type":"string","logicalType":"uuid"},"default":"123e4567-e89b-12d3-a456-426614174000"},{"name":"t","type":{"type":"long","logicalType":"timestamp-millis"},"default":0}]}"""
  private val EXPECTED_Logical =
    """{"type":"record","name":"Logical","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"u","type":{"type":"string","logicalType":"uuid"}},{"name":"t","type":{"type":"long","logicalType":"timestamp-millis"}},{"name":"d","type":{"type":"int","logicalType":"date"}},{"name":"dt","type":{"type":"long","logicalType":"timestamp-nanos"}},{"name":"bd","type":{"type":"bytes","logicalType":"decimal","precision":8,"scale":2}},{"name":"ts","type":{"type":"long","logicalType":"timestamp-millis"}}]}"""
  private val EXPECTED_Annotated =
    """{"type":"record","name":"Renamed","namespace":"custom.ns","doc":"record doc","fields":[{"name":"renamedField","type":"string","doc":"field doc","aliases":["oldField"],"fk":"fv"},{"name":"fx","type":{"type":"fixed","name":"fx","size":8}},{"name":"inner","type":{"type":"record","name":"Small","namespace":"field.ns","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]}},{"name":"nd","type":"int"},{"name":"er","type":{"type":"error","name":"Small","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]}},{"name":"blankAlias","type":"int"}],"rk":"rv","aliases":["OldName"]}"""
  private val EXPECTED_Failure =
    """{"type":"error","name":"Failure","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"msg","type":"string"}]}"""
  private val EXPECTED_Generics =
    """{"type":"record","name":"Generics","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"g","type":{"type":"record","name":"Gen__Int_String","fields":[{"name":"a","type":"int"},{"name":"b","type":"string"}]}},{"name":"e","type":{"type":"record","name":"Erased","fields":[{"name":"value","type":"long"}]}},{"name":"gg","type":{"type":"record","name":"Gen__Small_Option__Int","fields":[{"name":"a","type":{"type":"record","name":"Small","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]}},{"name":"b","type":["null","int"]}]}},{"name":"ga","type":{"type":"record","name":"Gen__Arg_Long","fields":[{"name":"a","type":{"type":"record","name":"NamedArg","fields":[{"name":"v","type":"int"}]}},{"name":"b","type":"long"}]}}]}"""
  private val EXPECTED_Color =
    """{"type":"enum","name":"Color","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","symbols":["Blue","Red","Green"]}"""
  private val EXPECTED_Shape =
    """[{"type":"record","name":"Circle","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"r","type":"double"}]},{"type":"record","name":"Square","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"side","type":"double"}]},{"type":"record","name":"Triangle","namespace":"shapes.ns","fields":[{"name":"a","type":"double"}]}]"""
  private val EXPECTED_Unions =
    """{"type":"record","name":"Unions","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"c","type":{"type":"enum","name":"Color","symbols":["Blue","Red","Green"]}},{"name":"s","type":[{"type":"record","name":"Circle","fields":[{"name":"r","type":"double"}]},{"type":"record","name":"Square","fields":[{"name":"side","type":"double"}]},{"type":"record","name":"Triangle","namespace":"shapes.ns","fields":[{"name":"a","type":"double"}]}]},{"name":"os","type":["null","Circle","Square","shapes.ns.Triangle"]},{"name":"e","type":["string",{"type":"record","name":"Small","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]}]},{"name":"dc","type":"Color","default":"Green"},{"name":"op","type":["null",{"type":"record","name":"PSecond","fields":[{"name":"b","type":"int"}]},{"type":"record","name":"PFirst","fields":[{"name":"a","type":"int"}]}],"default":null}]}"""
  private val EXPECTED_Tuples =
    """{"type":"record","name":"Tuples","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"a","type":{"type":"record","name":"Tuple2","namespace":"scala","fields":[{"name":"_1","type":"int"},{"name":"_2","type":"string"}]}},{"name":"b","type":{"type":"record","name":"Tuple3","namespace":"scala","fields":[{"name":"_1","type":"string"},{"name":"_2","type":{"type":"record","name":"Small","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]}},{"name":"_3","type":"long"}]}}]}"""
  private val EXPECTED_Wrapper =
    """{"type":"record","name":"Wrapper","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"w","type":{"type":"record","name":"WeirdName","fields":[{"name":"oddField","type":"int"}]}}]}"""
  private val EXPECTED_LocalThing =
    """{"type":"record","name":"LocalThing","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationTest","fields":[{"name":"a","type":"int"},{"name":"b","type":{"type":"record","name":"Small","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"x","type":"int"},{"name":"y","type":"string"}]}}]}"""
  private val EXPECTED_WeirdNamespace =
    """{"type":"record","name":"WeirdNamespace","namespace":"weirdns.subx","fields":[{"name":"a","type":"int"}]}"""
  private val EXPECTED_HasStage =
    """{"type":"record","name":"HasStage","namespace":"com.sksamuel.avro4s.codecs.SchemaDerivationAllocationFixtures","fields":[{"name":"stage","type":{"type":"enum","name":"Stage","symbols":["Alpha","Beta"],"default":"Beta"}},{"name":"other","type":"Stage","default":"Alpha"}]}"""
  private val EXPECTED_Sigma =
    """{"type":"record","name":"Sigma","namespace":"com.sksamuel.avro4s.schema","fields":[{"name":"a","type":"string"}]}"""
}

/** Two different records that share one full name. */
@AvroName("Small") @AvroNamespace("conflict") case class ConflictA(a: Int)
@AvroName("Small") @AvroNamespace("conflict") case class ConflictB(b: String)
case class ConflictHolder(first: ConflictA, second: ConflictB)
