package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.MapDecoder
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericDatumReader}
import org.apache.avro.io.{BinaryDecoder, DecoderFactory}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.lang.management.ManagementFactory
import java.util.List as JList
import java.util.concurrent.atomic.AtomicInteger
import scala.util.control.NoStackTrace

object DirectDecodeFailureCostTest {
  /** Without a stack trace, so a failure costs little itself. */
  final class Negative extends RuntimeException("negative") with NoStackTrace

  case class Item(value: Int)
  given SchemaFor[Item] = SchemaFor[Int].forType[Item]
  given Decoder[Item] = Decoder[Int].map(i => if (i < 0) throw new Negative else Item(i))

  case class Point(x: Int, y: Int, name: String)
  case class Place(item: Item, first: Point, second: Option[Point], points: List[Point])

  /** A custom decoder, which counts how often it is prepared. */
  case class Level(value: Int)
  val prepared = new AtomicInteger()
  val levelDecoder: Decoder[Level] = new Decoder[Level] {
    def decode(schema: Schema): Any => Level = {
      prepared.incrementAndGet()
      value => if (value.asInstanceOf[Int] < 0) throw new Negative else Level(value.asInstanceOf[Int])
    }
  }
}

/**
  * A value that fails to convert can be normal: the parameter takes its default, and the caller
  * sees no failure. So the direct path must not be much more expensive than the generic path. It
  * reads the rest of the record with Avro's readers. Those are expensive to build, so a reader
  * builds them once, and not for every failure.
  */
class DirectDecodeFailureCostTest extends AnyFunSuite with Matchers {
  import DirectDecodeFailureCostTest.{*, given}
  import DirectDecodeSupport.*

  private val threads = ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]

  /** The bytes that this thread allocates per failing call. */
  private def allocatedPerFailure(read: BinaryDecoder => Any, bytes: Array[Byte]): Long = {
    val calls = 500
    var in: BinaryDecoder = null
    def failOnce(): Unit = {
      in = DecoderFactory.get().binaryDecoder(bytes, in)
      try {
        read(in)
        fail("the value was converted")
      } catch { case _: Negative => () }
    }
    // The first call may build the readers.
    failOnce()
    in.isEnd shouldBe true
    val before = threads.getCurrentThreadAllocatedBytes
    (1 to calls).foreach(_ => failOnce())
    (threads.getCurrentThreadAllocatedBytes - before) / calls
  }

  private def costsLikeTheGenericPath[T](decoder: Decoder[T], schema: Schema, value: Any): Unit = {
    val bytes = binaryOf(schema, value)
    val reader = decoder.directReader(schema)
    val direct = allocatedPerFailure(DirectStreamReading.read(reader, _), bytes)
    val decode = decoder.decode(schema)
    val avro = new GenericDatumReader[Any](schema, schema, GenericData.get)
    val generic = allocatedPerFailure(in => decode(avro.read(null, in)), bytes)
    withClue(s"direct $direct B, generic $generic B per failure: ")(direct should be <= generic + generic / 2)
  }

  private val placeSchema = AvroSchema[Place]

  private def place(schema: Schema, item: Int) = {
    val point = recordOf(schema.getField("first").schema(), "x" -> 1, "y" -> 2, "name" -> "p")
    recordOf(schema, "item" -> item, "first" -> point, "second" -> point, "points" -> JList.of(point))
  }

  test("a failed record") {
    costsLikeTheGenericPath(Decoder[Place], placeSchema, place(placeSchema, -1))
  }

  test("a failed record whose fields arrive in another order") {
    val schema = List("item", "points", "second", "first").foldLeft(SchemaBuilder.record("Place").fields()) {
      (record, name) => record.name(name).`type`(placeSchema.getField(name).schema()).noDefault()
    }.endRecord()
    costsLikeTheGenericPath(Decoder[Place], schema, place(schema, -1))
  }

  private val bad = place(placeSchema, -1)
  private val good = place(placeSchema, 1)

  test("a failed list") {
    costsLikeTheGenericPath(Decoder[List[Place]], SchemaBuilder.array().items(placeSchema), JList.of(bad, good))
  }

  test("a failed array") {
    costsLikeTheGenericPath(Decoder[Array[Place]], SchemaBuilder.array().items(placeSchema), JList.of(bad, good))
  }

  test("a failed map") {
    // This map keeps its order: the bad entry is written first.
    val entries = new java.util.LinkedHashMap[String, Any]
    entries.put("a", bad)
    entries.put("b", good)
    costsLikeTheGenericPath(Decoder[Map[String, Place]], SchemaBuilder.map().values(placeSchema), entries)
  }

  test("a map prepares a custom decoder once even when a duplicate key replaces an invalid value") {
    val schema = SchemaBuilder.map().values().intType()
    // The last entry replaces the invalid one before the decoder sees it.
    val bytes = rawBytes { e =>
      e.writeLong(3L)
      for ((key, value) <- Seq("a" -> -1, "b" -> 2, "a" -> 3)) { e.writeString(key); e.writeInt(value) }
      e.writeLong(0L)
    }
    val before = prepared.get
    val reader = new MapDecoder[Level](levelDecoder).directReader(schema)
    for (_ <- 1 to 5)
      reader.read(DecoderFactory.get().binaryDecoder(bytes, null)) shouldBe Map("a" -> Level(3), "b" -> Level(2))
    prepared.get - before shouldBe 1
  }

  test("a reader of a map can be serialized after a failure, and the copy fails in the same way") {
    val schema = SchemaBuilder.map().values().intType()
    val bytes = binaryOf(schema, java.util.Map.of("a", -1))
    def failure(reader: DirectReader[?]): Throwable =
      intercept[DirectDecodingFailure](reader.read(DecoderFactory.get().binaryDecoder(bytes, null))).getCause
    val reader = new MapDecoder[Item](summon[Decoder[Item]]).directReader(schema)
    failure(reader) shouldBe a[Negative]
    failure(DirectDecodeParityTest.roundTrip(reader)) shouldBe a[Negative]
  }
}
