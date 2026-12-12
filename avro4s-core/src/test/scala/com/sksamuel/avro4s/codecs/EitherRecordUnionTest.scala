package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import scala.jdk.CollectionConverters.*

object EitherRecordUnionTest {
  sealed trait Shape
  final case class Circle(radius: Int) extends Shape
  @AvroName("Box") final case class Square(side: Int) extends Shape
  final case class Rejected(message: String)
  sealed trait Decision
  final case class Accepted(id: Int) extends Decision
  final case class Failed(reason: String) extends Decision
  final case class Holder(value: Either[Rejected, Shape])
}

class EitherRecordUnionTest extends AnyFunSuite with Matchers {
  import EitherRecordUnionTest.*

  private def roundTrip[T: Encoder: Decoder](schema: Schema)(values: T*): Unit = {
    val encode = Encoder[T].encode(schema)
    val decode = Decoder[T].decode(schema)
    values.foreach(value => decode(encode(value)) shouldBe value)
    for (format <- List(AvroFormat.Binary, AvroFormat.Json, AvroFormat.Data)) {
      val bytes = new ByteArrayOutputStream()
      val output = (format match {
        case AvroFormat.Binary => AvroOutputStream.binary(schema, Encoder[T])
        case AvroFormat.Json => AvroOutputStream.json(schema, Encoder[T])
        case AvroFormat.Data => AvroOutputStream.data(schema, Encoder[T])
      }).to(bytes).build()
      try values.foreach(output.write) finally output.close()
      val input = (format match {
        case AvroFormat.Binary => AvroInputStream.binary[T]
        case AvroFormat.Json => AvroInputStream.json[T]
        case AvroFormat.Data => AvroInputStream.data[T]
      }).from(bytes.toByteArray).build(schema, schema)
      try input.iterator.toList shouldBe values.toList finally input.close()
    }
  }

  test("a sealed-record right side works with scalar and record Left branches") {
    roundTrip[Either[String, Shape]](AvroSchema[Either[String, Shape]])(Left("no"), Right(Circle(2)), Right(Square(3)))
    roundTrip[Either[Rejected, Shape]](AvroSchema[Either[Rejected, Shape]])(Left(Rejected("no")), Right(Circle(2)), Right(Square(3)))
    roundTrip[Holder](AvroSchema[Holder])(Holder(Left(Rejected("no"))), Holder(Right(Square(3))))
  }

  test("right record branches may be reordered without changing their meaning") {
    val original = AvroSchema[Either[String, Shape]]
    val reversed = Schema.createUnion((original.getTypes.get(0) :: original.getTypes.asScala.drop(1).reverse.toList).asJava)
    roundTrip[Either[String, Shape]](reversed)(Right(Circle(2)), Right(Square(3)), Left("no"))
  }

  test("map and contramap wrappers preserve a derived right union's schema capability") {
    given Encoder[Shape] = Encoder.derived[Shape].contramap[Shape](identity)
    given Decoder[Shape] = Decoder.derived[Shape].map(identity)
    roundTrip[Either[String, Shape]](AvroSchema[Either[String, Shape]])(Right(Circle(7)), Left("no"))
  }

  test("a strict right decoder keeps the derived record union layout") {
    given Decoder[Shape] = Decoder.derived[Shape].strict
    roundTrip[Either[String, Shape]](AvroSchema[Either[String, Shape]])(Right(Circle(7)), Left("no"))
  }

  test("a strict left decoder still rejects two flattened record unions") {
    given Decoder[Shape] = Decoder.derived[Shape].strict
    val both = AvroSchema[Either[Shape, Decision]]
    intercept[Avro4sConfigurationException](Decoder[Either[Shape, Decision]].decode(both))
  }

  test("an option around the entire Either keeps its own null branch") {
    type Optional = Option[Either[String, Shape]]
    roundTrip[Optional](AvroSchema[Optional])(None, Some(Left("no")), Some(Right(Square(2))))
  }

  test("extra primitive branches and ordinary right codecs retain two-branch validation") {
    val primitive = Schema.createUnion(Schema.create(Schema.Type.INT), Schema.create(Schema.Type.LONG), Schema.create(Schema.Type.STRING))
    intercept[Avro4sConfigurationException](Encoder[Either[Int, Long]].encode(primitive))
    intercept[Avro4sConfigurationException](Encoder[Either[Int, Long]].directWriter(primitive))
    intercept[Avro4sConfigurationException](Decoder[Either[Int, Long]].decode(primitive))
    val records = AvroSchema[Either[String, Shape]]
    intercept[Avro4sConfigurationException](Encoder[Either[String, Circle]].encode(records))
    intercept[Avro4sConfigurationException](Decoder[Either[String, Circle]].decode(records))
    val mixed = Schema.createUnion((records.getTypes.asScala.toList :+ Schema.create(Schema.Type.LONG)).asJava)
    intercept[Avro4sConfigurationException](Encoder[Either[String, Shape]].encode(mixed))
    intercept[Avro4sConfigurationException](Decoder[Either[String, Shape]].decode(mixed))
    // Public helpers continue to mean exactly a union of two schemas.
    intercept[Avro4sConfigurationException](SchemaHelper.validateEitherSchema(records))
  }

  test("a left union remains unsupported instead of stealing the first right record") {
    val schema = AvroSchema[Either[Shape, Rejected]]
    intercept[Avro4sConfigurationException](Encoder[Either[Shape, Rejected]].encode(schema))
    intercept[Avro4sConfigurationException](Decoder[Either[Shape, Rejected]].decode(schema))
    val both = AvroSchema[Either[Shape, Decision]]
    // The right side supports unions too, but the schema carries no boundary.
    intercept[Avro4sConfigurationException](Encoder[Either[Shape, Decision]].encode(both))
    intercept[Avro4sConfigurationException](Encoder[Either[Shape, Decision]].directWriter(both))
    intercept[Avro4sConfigurationException](Decoder[Either[Shape, Decision]].decode(both))
  }

  private type OptionalLeft = Either[Option[Rejected], Shape]
  private val optionalLeft = AvroSchema[OptionalLeft]

  test("an optional left record is rejected before either writer prepares its children") {
    val encoder = Encoder[OptionalLeft]
    intercept[Avro4sConfigurationException](encoder.encode(optionalLeft)).getMessage should include("Either")
    intercept[Avro4sConfigurationException](encoder.directWriter(optionalLeft)).getMessage should include("Either")
  }

  test("an optional left record is rejected before a decoder can accept only Right values") {
    val decoder = Decoder[OptionalLeft]
    intercept[Avro4sConfigurationException](decoder.decode(optionalLeft)).getMessage should include("Either")
    intercept[Avro4sConfigurationException](decoder.directReader(optionalLeft)).getMessage should include("Either")
  }

  test("an unrelated named record is rejected by both branch guards") {
    val schema = AvroSchema[Either[String, Shape]]
    val other = Schema.createRecord("Other", null, "unrelated", false)
    other.setFields(List.empty[Schema.Field].asJava)
    intercept[Avro4sDecodingException](Decoder[Either[String, Shape]].decode(schema)(new GenericData.Record(other)))
  }
}
