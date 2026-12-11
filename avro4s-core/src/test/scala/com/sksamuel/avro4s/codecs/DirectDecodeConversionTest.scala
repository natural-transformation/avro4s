package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Conversion, LogicalType, Schema, SchemaBuilder}
import org.apache.avro.generic.IndexedRecord
import org.apache.avro.util.Utf8
import org.scalatest.Outcome
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.util.{ArrayList as JArrayList, Collection as JCollection, HashMap as JHashMap, List as JList, Map as JMap}
import scala.jdk.CollectionConverters.*

object DirectDecodeConversionTest {
  case class Secret(text: String, n: Int)
  case class Holder(before: Int, secret: Secret, after: Int)

  sealed trait Animal
  case class Cat(name: String) extends Animal
  case class Dog(name: String) extends Animal

  def logicalType(name: String, schema: Schema): Schema = new LogicalType(name).addToSchema(schema)

  /** Replaces the first field of a record. */
  val redacted = "direct-decode-test-redacted"
  val redacting: Conversion[IndexedRecord] = new Conversion[IndexedRecord] {
    override def getConvertedType: Class[IndexedRecord] = classOf[IndexedRecord]
    override def getLogicalTypeName: String = redacted
    override def fromRecord(value: IndexedRecord, schema: Schema, tpe: LogicalType): IndexedRecord = {
      value.put(0, new Utf8("***"))
      value
    }
  }

  /** Turns every record into a Dog record. */
  val everyDog = "direct-decode-test-every-dog"
  val dogSchema: Schema = SchemaBuilder.record("Dog").namespace(AvroSchema[Dog].getNamespace).fields().requiredString("name").endRecord()
  val turningIntoDogs: Conversion[IndexedRecord] = new Conversion[IndexedRecord] {
    override def getConvertedType: Class[IndexedRecord] = classOf[IndexedRecord]
    override def getLogicalTypeName: String = everyDog
    override def fromRecord(value: IndexedRecord, schema: Schema, tpe: LogicalType): IndexedRecord =
      DirectDecodeSupport.recordOf(dogSchema, "name" -> value.get(0))
  }

  /** Reverses an array. Rejects an empty one. */
  val reversed = "direct-decode-test-reversed"
  val reversing: Conversion[JList[Any]] = new Conversion[JList[Any]] {
    override def getConvertedType: Class[JList[Any]] = classOf[JList[Any]]
    override def getLogicalTypeName: String = reversed
    override def fromArray(value: JCollection[?], schema: Schema, tpe: LogicalType): JList[Any] = {
      if (value.isEmpty) throw new IllegalArgumentException("empty")
      val list = new JArrayList[Any](value)
      java.util.Collections.reverse(list)
      list
    }
  }

  /** Adds one entry to a map. */
  val extended = "direct-decode-test-extended"
  val extending: Conversion[JMap[Any, Any]] = new Conversion[JMap[Any, Any]] {
    override def getConvertedType: Class[JMap[Any, Any]] = classOf[JMap[Any, Any]]
    override def getLogicalTypeName: String = extended
    override def fromMap(value: JMap[?, ?], schema: Schema, tpe: LogicalType): JMap[Any, Any] = {
      val map = new JHashMap[Any, Any](value)
      map.put(new Utf8("extra"), Integer.valueOf(1))
      map
    }
  }
}

/**
  * Avro's generic reader applies a registered conversion to a schema of any type, also to
  * records, arrays, maps and union branches. The direct readers must not skip it.
  */
class DirectDecodeConversionTest extends AnyFunSuite with Matchers {
  import DirectDecodeConversionTest.*
  import DirectDecodeSupport.*

  override def withFixture(test: NoArgTest): Outcome =
    withConversions(redacting, turningIntoDogs, reversing, extending)(super.withFixture(test))

  private def readAll[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): List[T] = {
    val (generic, direct) = bothOutcomes(decoder, schema, bytes)
    direct shouldBe generic
    AvroInputStream.binary[T](using decoder).from(bytes).build(schema, schema).iterator.toList
  }

  test("a conversion of a record") {
    val schema = AvroSchema[Holder]
    val secret = logicalType(redacted, schema.getField("secret").schema())
    val bytes = binaryOf(schema, recordOf(schema, "before" -> 1, "secret" -> recordOf(secret, "text" -> "password", "n" -> 7), "after" -> 2))
    readAll(Decoder[Holder], schema, bytes) shouldBe List(Holder(1, Secret("***", 7), 2))
  }

  private val ints = logicalType(reversed, SchemaBuilder.array().items().intType())
  private val threeInts = binaryOf(SchemaBuilder.array().items().intType(), java.util.List.of(1, 2, 3))

  test("a conversion of an array, for every collection that reads arrays") {
    readAll(Decoder[List[Int]], ints, threeInts) shouldBe List(List(3, 2, 1))
    readAll(Decoder[Seq[Int]], ints, threeInts) shouldBe List(Seq(3, 2, 1))
    readAll(Decoder[Vector[Int]], ints, threeInts) shouldBe List(Vector(3, 2, 1))
    readAll(Decoder[Set[Int]], ints, threeInts).map(_.toList) shouldBe List(List(3, 2, 1))
    readAll(Decoder[Array[Int]], ints, threeInts).map(_.toList) shouldBe List(List(3, 2, 1))
  }

  test("a conversion of an array that rejects the value") {
    val (generic, direct) = bothOutcomes(Decoder[List[Int]], ints, rawBytes(_.writeLong(0L)))
    direct shouldBe generic
    direct.toString should include("empty")
  }

  test("a conversion of a map") {
    val schema = logicalType(extended, SchemaBuilder.map().values().intType())
    val bytes = binaryOf(SchemaBuilder.map().values().intType(), java.util.Map.of("a", 5))
    readAll(Decoder[Map[String, Int]], schema, bytes) shouldBe List(Map("a" -> 5, "extra" -> 1))
  }

  test("a conversion of a union branch that gives the record of another branch") {
    val union = AvroSchema[Animal]
    val cat = union.getTypes.asScala.indexWhere(_.getName == "Cat")
    logicalType(everyDog, union.getTypes.get(cat))
    val bytes = rawBytes { e => e.writeIndex(cat); e.writeString("rex") }
    readAll(Decoder[Animal], union, bytes) shouldBe List(Dog("rex"))
  }
}
