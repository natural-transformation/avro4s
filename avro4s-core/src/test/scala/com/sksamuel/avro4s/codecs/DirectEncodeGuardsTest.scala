package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.Encoder
import org.apache.avro.generic.GenericData
import org.apache.avro.{Conversion, LogicalType, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite

import scala.jdk.CollectionConverters.*

object DirectEncodeGuardsTest {

  // A logical type of this test's own. All suites share one JVM and one GenericData.get(), so
  // a conversion for one of Avro's own types would change other tests.
  private val shifted = new LogicalType("direct-encode-guards-shifted")

  /** Adds 1000 to every long of the test's own logical type. */
  private final class ShiftingConversion extends Conversion[java.lang.Long] {
    override def getConvertedType: Class[java.lang.Long] = classOf[java.lang.Long]
    override def getLogicalTypeName: String = shifted.getName
    override def toLong(value: java.lang.Long, schema: Schema, logicalType: LogicalType): java.lang.Long = value + 1000L
  }
}

/** Checks that decide when a stream must not write a value directly, or which branch it writes. */
class DirectEncodeGuardsTest extends AnyFunSuite with StreamParity {

  import DirectEncodeGuardsTest.*

  private val int = Schema.create(Schema.Type.INT)
  private val long = Schema.create(Schema.Type.LONG)

  private def record(fields: (String, Schema)*): Schema =
    Schema.createRecord("Fields", null, "guards", false,
      fields.map((name, schema) => new Schema.Field(name, schema, null, null: AnyRef)).asJava)

  test("a stream applies a conversion that is registered on GenericData") {
    val schema = shifted.addToSchema(Schema.create(Schema.Type.LONG))
    val registered = GenericData.get().getConversions
    registered.isEmpty shouldBe true
    val conversion = new ShiftingConversion
    GenericData.get().addLogicalTypeConversion(conversion)
    try {
      streamsLikeGenericPath(Encoder[Long], schema)(5L, -1L)
      streamsLikeGenericPath(Encoder[List[Long]], Schema.createArray(schema))(List(1L, 2L))
      // The conversion runs: 5 is written as 1005.
      byStream(Encoder[Long], schema)(5L).bytes shouldBe byStream(Encoder[Long], long)(1005L).bytes
    } finally registered.remove(conversion)
    registered.isEmpty shouldBe true
  }

  test("a tuple with a record whose fields are in another order") {
    streamsLikeGenericPath(Encoder[(Int, Int)], record("_2" -> int, "_1" -> int))((1, 2), (3, 4))
    val strings = Seq("_1", "_2", "_3")
    strings.permutations.foreach { names =>
      val schema = record(names.map(_ -> Schema.create(Schema.Type.STRING))*)
      streamsLikeGenericPath(Encoder[(String, String, String)], schema)(("a", "bb", "ccc"))
    }
    byStream(Encoder[(Int, Int)], record("_2" -> int, "_1" -> int))((1, 2)).bytes shouldBe Seq[Byte](4, 2)
  }

  test("a tuple with a record whose fields have other names, or more fields") {
    streamsLikeGenericPath(Encoder[(Int, Int)], record("a" -> int, "b" -> int))((1, 2))
    val nullable = Schema.createUnion(Schema.create(Schema.Type.NULL), int)
    streamsLikeGenericPath(Encoder[(Int, Int)], record("_1" -> int, "_2" -> int, "_3" -> nullable))((1, 2))
    streamsLikeGenericPath(Encoder[(Int, Int)], record("_0" -> nullable, "_1" -> int, "_2" -> int))((1, 2))
  }

  test("an Option with a union that lists null last") {
    val schema = SchemaBuilder.unionOf.stringType.and.nullType.endUnion
    streamsLikeGenericPath(Encoder[Option[String]], schema)(Some("a"), None)
    byStream(Encoder[Option[String]], schema)(Some("a"), None).bytes shouldBe Seq[Byte](0, 2, 97, 2)
  }

  test("an Option of an Either with a union that lists null in the middle") {
    val schema = SchemaBuilder.unionOf.stringType.and.nullType.and.intType.endUnion
    streamsLikeGenericPath(Encoder[Option[Either[String, Int]]], schema)(Some(Left("a")), None, Some(Right(7)))
  }
}
