package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroOutputStream, Encoder}
import org.apache.avro.file.{DataFileReader, SeekableByteArrayInput}
import org.apache.avro.generic.{GenericDatumReader, GenericRecord}
import org.apache.avro.{LogicalTypes, Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite

import java.io.ByteArrayOutputStream
import java.time.LocalDate
import scala.jdk.CollectionConverters.*

/**
  * Avro picks the branch of a union by the type of the value, so the order of the branches
  * does not matter. An Either prepares its Left with the first branch and its Right with
  * the second, so with a union in the other order each side is prepared for the other's
  * branch. The bytes must still be those of the branch the value goes to.
  */
object DirectEncodeUnionBranchTest {

  final case class Reading(id: Int, value: Either[Long, Double], unit: String)
  val readingEncoder: Encoder[Reading] = Encoder[Reading]
  // A hand-written schema: the derived one lists the branches in the order [long, double].
  val readingSchema: Schema = SchemaBuilder.record("Reading").fields()
    .requiredInt("id")
    .name("value").`type`(SchemaBuilder.unionOf.doubleType.and.longType.endUnion).noDefault()
    .requiredString("unit")
    .endRecord()

  /** A mapped number. The mapping counts its calls. */
  final case class Counted(value: Long)
  var mappings = 0
  val countedEncoder: Encoder[Counted] = Encoder[Long].contramap[Counted] { counted =>
    mappings += 1
    counted.value
  }
}

class DirectEncodeUnionBranchTest extends AnyFunSuite with StreamParity {

  import DirectEncodeUnionBranchTest.*

  private val longInt = SchemaBuilder.unionOf.longType.and.intType.endUnion
  private val doubleLong = SchemaBuilder.unionOf.doubleType.and.longType.endUnion
  private val big = 1L << 40

  test("an Either of an Int and a Long with the union [long, int]") {
    streamsLikeGenericPath(Encoder[Either[Int, Long]], longInt)(Left(5), Right(big), Right(7L), Right(-big))
  }

  test("an Either of an Int and a Double with the union [double, int]") {
    val schema = SchemaBuilder.unionOf.doubleType.and.intType.endUnion
    streamsLikeGenericPath(Encoder[Either[Int, Double]], schema)(Left(5), Right(2.5))
  }

  test("an Either of a Float and a Double with the union [double, float]") {
    val schema = SchemaBuilder.unionOf.doubleType.and.floatType.endUnion
    streamsLikeGenericPath(Encoder[Either[Float, Double]], schema)(Left(1.5f), Right(0.1))
  }

  test("an Either of two equal types with a union of two numbers") {
    val schema = SchemaBuilder.unionOf.doubleType.and.floatType.endUnion
    streamsLikeGenericPath(Encoder[Either[Double, Double]], schema)(Left(1.5), Right(2.5))
  }

  test("an Either of a LocalDate and a Long with the union [long, date]") {
    val date = LogicalTypes.date().addToSchema(Schema.create(Schema.Type.INT))
    val schema = Schema.createUnion(Schema.create(Schema.Type.LONG), date)
    streamsLikeGenericPath(Encoder[Either[LocalDate, Long]], schema)(Left(LocalDate.of(2026, 12, 8)), Right(big))
  }

  test("an Either inside an Option and inside a List") {
    val nullable = SchemaBuilder.unionOf.nullType.and.longType.and.intType.endUnion
    streamsLikeGenericPath(Encoder[Option[Either[Int, Long]]], nullable)(None, Some(Left(5)), Some(Right(big)))
    streamsLikeGenericPath(Encoder[List[Either[Int, Long]]], Schema.createArray(longInt))(List(Left(1), Right(big), Left(2)))
  }

  test("a record field, through a binary stream") {
    streamsLikeGenericPath(readingEncoder, readingSchema)(Reading(1, Left(5L), "m"), Reading(2, Right(2.5), "s"))
  }

  test("a record field, through a data stream and Avro's own reader") {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.data[Reading](readingSchema, readingEncoder).to(out).build()
    stream.write(Reading(1, Left(5L), "m"))
    stream.write(Reading(2, Right(2.5), "s"))
    stream.close()
    val reader = new DataFileReader[GenericRecord](new SeekableByteArrayInput(out.toByteArray), new GenericDatumReader[GenericRecord]())
    val read = try reader.iterator.asScala.map(_.toString).toList finally reader.close()
    read shouldBe List("""{"id": 1, "value": 5, "unit": "m"}""", """{"id": 2, "value": 2.5, "unit": "s"}""")
  }

  test("a function given to contramap runs once per value") {
    val either = Encoder.eitherEncoder[Counted, Double](using countedEncoder, Encoder[Double])
    mappings = 0
    val written = byStream(either, doubleLong)(Left(Counted(big)), Right(0.5), Left(Counted(3)))
    mappings shouldBe 2
    written shouldBe byGenericPath(either, doubleLong)(Left(Counted(big)), Right(0.5), Left(Counted(3)))
  }
}
