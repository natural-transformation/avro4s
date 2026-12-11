package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroBinaryOutputStream, AvroOutputStream, AvroSortPriority, DirectWriter, Encoder, ImmutableRecord, PreparedEncoder}
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericDatumWriter
import org.apache.avro.io.{EncoderFactory, Encoder => AvroEncoder}
import org.apache.avro.util.Utf8
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Using

object DirectEncodeParityTest {
  /** Every custom encoder below logs its name when it is prepared. */
  val preparedLog: ListBuffer[String] = ListBuffer.empty

  def logging[T](name: String)(toGeneric: (Schema, T) => AnyRef): Encoder[T] = new Encoder[T] {
    def encode(schema: Schema): T => AnyRef = {
      preparedLog.synchronized(preparedLog += name)
      value => toGeneric(schema, value)
    }
  }

  sealed trait Animal
  final case class Zebra(stripes: Int) extends Animal
  @AvroSortPriority(5) final case class Ant(legs: Int) extends Animal
  final case class Bee(name: String) extends Animal

  sealed trait Level
  @AvroSortPriority(1) case object Low extends Level
  case object Mid extends Level
  @AvroSortPriority(3) case object High extends Level
  case object Top extends Level

  def record(schema: Schema, values: AnyRef*): ImmutableRecord = ImmutableRecord(schema, values.toVector)

  val animalSchema: Schema = com.sksamuel.avro4s.AvroSchema[Animal]
  val animalEncoder: Encoder[Animal] = {
    given Encoder[Zebra] = logging[Zebra]("Zebra")((s, z) => record(s, Integer.valueOf(z.stripes)))
    given Encoder[Ant] = logging[Ant]("Ant")((s, a) => record(s, Integer.valueOf(a.legs)))
    given Encoder[Bee] = logging[Bee]("Bee")((s, b) => record(s, new Utf8(b.name)))
    Encoder[Animal]
  }
  val levelSchema: Schema = com.sksamuel.avro4s.AvroSchema[Level]
  val levelEncoder: Encoder[Level] = Encoder[Level]
}

/**
  * Preparation parity, failure atomicity and the paths streams choose: with the direct
  * path a stream must prepare, fail and leave its output exactly as the generic path does.
  */
class DirectEncodeParityTest extends AnyFunSuite with Matchers {

  import DirectEncodeCoverageFixtures.*
  import DirectEncodeFixtures.*
  import DirectEncodeParityTest.*

  private def binary[T](schema: Schema, encoder: Encoder[T], values: T*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[T](schema, encoder).to(out).build()
    values.foreach(stream.write)
    stream.close()
    out.toByteArray
  }

  private def genericStream[T](encoder: Encoder[T], schema: Schema, values: T*): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val binary = EncoderFactory.get().binaryEncoder(out, null)
    val writer = new GenericDatumWriter[Any](schema)
    val encode = encoder.encode(schema)
    values.foreach(v => writer.write(encode(v), binary))
    binary.flush()
    out.toByteArray
  }

  /** The number of custom preparations that `body` causes. */
  private def preparations(body: => Any): Int = {
    val before = customPreparations.get()
    body
    customPreparations.get() - before
  }

  test("a stream prepares each nested custom encoder exactly as often as encode(schema) does") {
    val generic = preparations(withCustomEncoder.encode(withCustomSchema))
    // customInner in inner, maybe, list and map; customCircle in shape and shapes.
    generic shouldBe 6
    val values = (0 until 6).map(withCustom)
    preparations(binary(withCustomSchema, withCustomEncoder, values*)) shouldBe generic
    preparations {
      val out = new ByteArrayOutputStream()
      val stream = AvroOutputStream.data[WithCustom](withCustomSchema, withCustomEncoder).to(out).build()
      values.foreach(stream.write)
      stream.close()
    } shouldBe generic
    binary(withCustomSchema, withCustomEncoder, values*) shouldBe genericStream(withCustomEncoder, withCustomSchema, values*)
  }

  test("union subtypes are prepared in the order of encode(schema)") {
    preparedLog.clear()
    animalEncoder.encode(animalSchema)
    val generic = preparedLog.toList
    preparedLog.clear()
    animalEncoder.directWriter(animalSchema)
    preparedLog.toList shouldBe generic
    // No priority is 999999, the highest, so Ant with priority 5 comes last.
    generic shouldBe List("Bee", "Zebra", "Ant")
    val animals = Seq(Zebra(3), Ant(6), Bee("b"))
    binary(animalSchema, animalEncoder, animals*) shouldBe genericStream(animalEncoder, animalSchema, animals*)
  }

  test("enum symbols follow the order of encode(schema), with sort priorities") {
    val levels = Seq(Low, Mid, High, Top)
    binary(levelSchema, levelEncoder, levels*) shouldBe genericStream(levelEncoder, levelSchema, levels*)
  }

  test("a failed custom preparation fails the stream build once, with the same exception") {
    failingAttempts.set(0)
    val generic = intercept[IllegalStateException](failingNestedEncoder.encode(failingNestedSchema))
    failingAttempts.get() shouldBe 1

    failingAttempts.set(0)
    val builder = AvroOutputStream.binary[FailingNested](failingNestedSchema, failingNestedEncoder).to(new ByteArrayOutputStream())
    val direct = intercept[IllegalStateException](builder.build())
    direct.getMessage shouldBe generic.getMessage
    // Not prepared a second time inside the same build.
    failingAttempts.get() shouldBe 1
    // The next stream prepares again and works.
    val value = FailingNested(1, List(inner))
    binary(failingNestedSchema, failingNestedEncoder, value) shouldBe genericStream(failingNestedEncoder, failingNestedSchema, value)

    failingAttempts.set(0)
    val data = AvroOutputStream.data[FailingNested](failingNestedSchema, failingNestedEncoder).to(new ByteArrayOutputStream())
    intercept[IllegalStateException](data.build()).getMessage shouldBe generic.getMessage
    failingAttempts.get() shouldBe 1
  }

  test("a built-in preparation error after a custom encoder: the same error and the same custom preparations") {
    val fields = withCustomSchema.getFields.asScala.map { f =>
      // The list field gets a STRING schema: preparing List[Inner] fails after the custom fields before it.
      val schema = if (f.name == "list") SchemaBuilder.builder.stringType else f.schema()
      new Schema.Field(f, schema)
    }.asJava
    val broken = Schema.createRecord(withCustomSchema.getName, null, withCustomSchema.getNamespace, false, fields)
    var genericError: Throwable = null
    val generic = preparations { genericError = intercept[Throwable](withCustomEncoder.encode(broken)) }
    var streamError: Throwable = null
    val direct = preparations {
      streamError = intercept[Throwable](AvroOutputStream.binary[WithCustom](broken, withCustomEncoder).to(new ByteArrayOutputStream()).build())
    }
    streamError.getClass shouldBe genericError.getClass
    streamError.getMessage shouldBe genericError.getMessage
    direct shouldBe generic
  }

  test("PreparedEncoder prepares one direct writer for its schema instance, and forwards other schemas") {
    val wrapper = new PreparedEncoder(withCustomEncoder, withCustomSchema)
    val once = preparations(withCustomEncoder.encode(withCustomSchema))
    val expected = (0 until 5).map(i => genericStream(withCustomEncoder, withCustomSchema, withCustom(i)))
    preparations {
      val first = wrapper.directWriter(withCustomSchema)
      wrapper.directWriter(withCustomSchema) should be theSameInstanceAs first
      // One stream per message: no further preparation.
      for (i <- 0 until 5) binary(withCustomSchema, wrapper, withCustom(i)) shouldBe expected(i)
    } shouldBe once
    // The encode function is prepared on its own, also once.
    preparations { wrapper.encode(withCustomSchema); wrapper.encode(withCustomSchema) } shouldBe once
    // An equal schema that is another instance is prepared every time and not kept.
    val copy = new Schema.Parser().parse(withCustomSchema.toString)
    preparations { wrapper.directWriter(copy); wrapper.directWriter(copy) } shouldBe 2 * once
    // Neither of the two is serialized, so a restored wrapper prepares each of them again,
    // once. It keys on its own restored schema. That is the instance restored with it,
    // because both are written as one object graph.
    val (restored, restoredSchema) = roundTrip((wrapper, withCustomSchema))
    preparations {
      restored.directWriter(restoredSchema) should be theSameInstanceAs restored.directWriter(restoredSchema)
      for (i <- 0 until 5) binary(restoredSchema, restored, withCustom(i)) shouldBe expected(i)
    } shouldBe once
    preparations { restored.encode(restoredSchema); restored.encode(restoredSchema) } shouldBe once
    // The original schema is another instance for it, so it is prepared every time.
    preparations { restored.directWriter(withCustomSchema); restored.directWriter(withCustomSchema) } shouldBe 2 * once
  }

  test("PreparedEncoder keeps no failed direct writer") {
    failingAttempts.set(0)
    val wrapper = new PreparedEncoder(failingNestedEncoder, failingNestedSchema)
    intercept[IllegalStateException](wrapper.directWriter(failingNestedSchema))
    val writer = wrapper.directWriter(failingNestedSchema)
    wrapper.directWriter(failingNestedSchema) should be theSameInstanceAs writer
    failingAttempts.get() shouldBe 2
  }

  test("a custom DirectWriter is used by binary streams, and a failure inside it leaves nothing in the stream") {
    val longSchema = SchemaBuilder.builder.longType
    val custom: Encoder[Long] = new Encoder[Long] {
      def encode(schema: Schema): Long => AnyRef = value => java.lang.Long.valueOf(value)
      override def directWriter(schema: Schema): DirectWriter[Long] = new DirectWriter[Long] {
        def write(value: Long, out: AvroEncoder): Unit = {
          out.writeLong(value)
          if (value < 0) throw new IllegalArgumentException("negative")
        }
      }
    }
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Long](longSchema, custom).to(out).build()
    stream.write(1L)
    intercept[IllegalArgumentException](stream.write(-1L))
    stream.write(2L)
    stream.close()
    out.toByteArray shouldBe genericStream(Encoder[Long], longSchema, 1L, 2L)
  }

  test("an encoder failure inside a map value writes nothing") {
    val schema = SchemaBuilder.map.values.`type`(innerSchema)
    val throwing: Encoder[Inner] = new Encoder[Inner] {
      def encode(s: Schema): Inner => AnyRef = value =>
        if (value.x < 0) throw new IllegalStateException("bad value")
        else ImmutableRecord(s, Vector(Integer.valueOf(value.x), new Utf8(value.name)))
    }
    val maps = Encoder.mapEncoder(using throwing)
    val good1 = Map("a" -> inner, "b" -> Inner(2, "b"))
    val bad = Map("a" -> inner, "b" -> Inner(-1, "b"), "c" -> inner)
    val good2 = Map("Aa" -> inner, "BB" -> Inner(3, "c"), "x" -> inner)
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[Map[String, Inner]](schema, maps).to(out).build()
    stream.write(good1)
    intercept[IllegalStateException](stream.write(bad))
    stream.write(good2)
    stream.close()
    out.toByteArray shouldBe genericStream(maps, schema, good1, good2)
  }

  test("a value no union branch accepts fails in the generic writer, leaving the binary stream as the generic path does") {
    // The custom encoder returns a string, but the union only has null and the Inner record.
    val stringy: Encoder[Inner] = new Encoder[Inner] {
      def encode(s: Schema): Inner => AnyRef = value => new Utf8(value.name)
    }
    val optional = Encoder.given_Encoder_Option(using stringy)
    val schema = SchemaBuilder.record("Holder2").fields()
      .requiredInt("first").name("value").`type`(SchemaBuilder.unionOf.nullType.and.`type`(innerSchema).endUnion).noDefault().endRecord()
    val pair: Encoder[(Int, Option[Inner])] = new Encoder[(Int, Option[Inner])] {
      def encode(s: Schema): ((Int, Option[Inner])) => AnyRef = {
        val encodeOption = optional.encode(s.getField("value").schema())
        value => ImmutableRecord(s, Vector(Integer.valueOf(value._1), encodeOption(value._2)))
      }
      override def directWriter(s: Schema): DirectWriter[(Int, Option[Inner])] = {
        val option = optional.directWriter(s.getField("value").schema())
        (value, out) => { out.writeInt(value._1); option.write(value._2, out) }
      }
    }
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[(Int, Option[Inner])](schema, pair).to(out).build()
    stream.write((1, None))
    val direct = intercept[Exception](stream.write((2, Some(inner))))
    stream.flush()

    val expected = new ByteArrayOutputStream()
    val encoder = EncoderFactory.get().binaryEncoder(expected, null)
    val writer = new GenericDatumWriter[Any](schema)
    val encode = pair.encode(schema)
    writer.write(encode((1, None)), encoder)
    val generic = intercept[Exception](writer.write(encode((2, Some(inner))), encoder))
    encoder.flush()
    direct.getClass shouldBe classOf[org.apache.avro.UnresolvedUnionException]
    generic.getClass shouldBe classOf[org.apache.avro.UnresolvedUnionException]
    out.toByteArray shouldBe expected.toByteArray
  }

  test("JSON streams and blocking binary encoders keep the generic path") {
    val noDirect: Encoder[Inner] = new Encoder[Inner] {
      def encode(s: Schema): Inner => AnyRef = innerEncoder.encode(s)
      override def directWriter(s: Schema): DirectWriter[Inner] = throw new UnsupportedOperationException("direct path")
    }
    // A binary stream asks for the direct writer.
    intercept[UnsupportedOperationException](AvroOutputStream.binary[Inner](innerSchema, noDirect).to(new ByteArrayOutputStream()).build())
    // A JSON stream does not.
    val json = new ByteArrayOutputStream()
    val stream = AvroOutputStream.json[Inner](innerSchema, noDirect).to(json).build()
    stream.write(inner)
    stream.close()
    val expectedJson = new ByteArrayOutputStream()
    val jsonEncoder = EncoderFactory.get().jsonEncoder(innerSchema, expectedJson)
    new GenericDatumWriter[Any](innerSchema).write(innerEncoder.encode(innerSchema)(inner), jsonEncoder)
    jsonEncoder.flush()
    json.toString("UTF-8") shouldBe expectedJson.toString("UTF-8")
    // Nor does a stream over a blocking binary encoder, which writes arrays in blocks.
    val outers = Seq(Outer(inner, Some(inner), List.fill(30)(inner), None))
    val blockingEncoders = Seq[java.io.OutputStream => org.apache.avro.io.Encoder](
      EncoderFactory.get().blockingBinaryEncoder(_, null), EncoderFactory.get().blockingDirectBinaryEncoder(_, null))
    for (newEncoder <- blockingEncoders) {
      val blocking = new ByteArrayOutputStream()
      val blockingStream = new AvroBinaryOutputStream[Outer](outerSchema, blocking, newEncoder(blocking))(using outerEncoder)
      outers.foreach(blockingStream.write)
      blockingStream.close()
      val expectedBlocking = new ByteArrayOutputStream()
      val blockingEncoder = newEncoder(expectedBlocking)
      outers.foreach(o => new GenericDatumWriter[Any](outerSchema).write(outerEncoder.encode(outerSchema)(o), blockingEncoder))
      blockingEncoder.flush()
      blocking.toByteArray shouldBe expectedBlocking.toByteArray
    }
  }

  test("a binary stream over Avro's direct binary encoder writes the bytes of the generic path") {
    val values = (0 until 5).map(withCustom)
    val out = new ByteArrayOutputStream()
    val stream = new AvroBinaryOutputStream[WithCustom](withCustomSchema, out, EncoderFactory.get().directBinaryEncoder(out, null))(using withCustomEncoder)
    values.foreach(stream.write)
    stream.close()
    out.toByteArray shouldBe genericStream(withCustomEncoder, withCustomSchema, values*)
  }

  test("a used direct writer with custom nodes survives Java serialization, and is shared by many threads") {
    val writer = withCustomEncoder.directWriter(withCustomSchema)
    val values = (0 until 40).map(withCustom)
    val expected = values.map(v => genericBytes(withCustomEncoder, withCustomSchema, v))
    def bytes(w: DirectWriter[WithCustom], v: WithCustom): Array[Byte] = {
      val scratch = new com.sksamuel.avro4s.ScratchEncoder(8)
      w.write(v, scratch)
      val out = new ByteArrayOutputStream()
      val binary = EncoderFactory.get().binaryEncoder(out, null)
      scratch.copyTo(binary)
      binary.flush()
      out.toByteArray
    }
    // Used first, so the fallback nodes hold their generic writers and union writers.
    values.indices.foreach(i => bytes(writer, values(i)) shouldBe expected(i))
    val restored = roundTrip(writer)
    values.indices.foreach(i => bytes(restored, values(i)) shouldBe expected(i))

    val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
    try {
      val shared = withCustomEncoder.directWriter(withCustomSchema)
      val tasks = (0 until 32).map { t =>
        pool.submit(new java.util.concurrent.Callable[Boolean] {
          def call(): Boolean = (0 until 100).forall { n =>
            val i = (t + n) % values.size
            java.util.Arrays.equals(bytes(shared, values(i)), expected(i))
          }
        })
      }
      tasks.forall(_.get(60, java.util.concurrent.TimeUnit.SECONDS)) shouldBe true
    } finally pool.shutdownNow()
  }

  private def roundTrip[A](value: A): A = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray)))(_.readObject().asInstanceOf[A])
  }
}
