package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.util.UUID
import java.util.concurrent.{Callable, CyclicBarrier, Executors, TimeUnit}

object StrictDecodingTest {
  case class Timed(time: java.time.LocalDateTime = java.time.LocalDateTime.MIN)
  case class Number(value: Double = -1.0)
  val defaultId: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")
  case class Value(id: UUID = defaultId)
  case class Nested(values: List[Value] = Nil)
  case class Deferred(values: Seq[Value])
  case class Count(value: Int = 99)
  case class Counts(value: List[Int] = List(99))
  case class Prices(value: Option[BigDecimal] = None)
  case class Text(value: String)
  case class NullableFlag(flag: Boolean = true)
  case class NullableByte(value: Byte = 7)
  case object Only
  private var defaults = 0
  def nextDefault(): Int = { defaults += 1; defaults }
  case class Transient(id: Int, @AvroTransient(useDefault = true) local: Int = nextDefault())
}

class StrictDecodingTest extends AnyFunSuite with Matchers {
  import StrictDecodingTest.*
  import DirectDecodeSupport.*

  test("invalid values remain recoverable, while codec configuration errors propagate on both paths") {
    val time = AvroSchema[java.time.LocalDateTime]
    val schema = Schema.createRecord("Timed", null, null, false, java.util.List.of(new Schema.Field("time", time)))
    val row = new GenericData.Record(schema)
    row.put(0, "bad datum")
    val decoder = Decoder[Timed]
    decoder.decode(schema)(row) shouldBe Timed()
    decoder.withPolicy(DecodingPolicy.RejectConfigurationErrors).decode(schema)(row) shouldBe Timed()
    intercept[Avro4sDecodingException](decoder.withPolicy(DecodingPolicy.RejectConfigurationErrors).strict.decode(schema)(row))
    intercept[Avro4sDecodingException](decoder.strict.decode(schema)(row))

    given Decoder[Double] = new Decoder[Double] {
      def decode(schema: Schema): Any => Double = _ => throw new Avro4sConfigurationException("invalid configuration")
    }
    val s = AvroSchema[StrictDecodingTest.Number]
    val number = new PreparedDecoder(Decoder[StrictDecodingTest.Number], s)
    val data = rawBytes(_.writeDouble(42.0))
    val checked = number.withPolicy(DecodingPolicy.RejectConfigurationErrors)
    for (_ <- 1 to 2) {
      generic(number, s, data) shouldBe StrictDecodingTest.Number()
      direct(number, s, data) shouldBe StrictDecodingTest.Number()
      intercept[Avro4sConfigurationException](generic(checked, s, data))
      intercept[Avro4sConfigurationException](direct(checked, s, data))
    }
  }

  private val schema = AvroSchema[Value]
  private val compatible = Decoder[Value]
  private val strict = compatible.strict
  private def bad = recordOf(schema, "id" -> "not-a-uuid")

  test("strict decoding rejects a present invalid field while compatibility keeps its default") {
    val bytes = binaryOf(schema, bad)
    generic(compatible, schema, bytes) shouldBe Value()
    direct(compatible, schema, bytes) shouldBe Value()
    intercept[IllegalArgumentException](generic(strict, schema, bytes))
    intercept[IllegalArgumentException](direct(strict, schema, bytes))
    // A failed strict call must not change subsequent compatible calls.
    generic(compatible, schema, bytes) shouldBe Value()
    direct(compatible, schema, bytes) shouldBe Value()
  }

  test("configuration checks distinguish a mismatched field type from a malformed datum") {
    val reader = AvroSchema[Count]
    val checked = Decoder[Count].withPolicy(DecodingPolicy.RejectConfigurationErrors)
    val read = FromRecord[Count](reader)(using checked)
    def row(schema: Schema) = recordOf(SchemaBuilder.record("Old").fields().name("value")
      .`type`(schema).noDefault().endRecord(), "value" -> "bad")

    val wrong = row(AvroSchema[String])
    val error = intercept[Avro4sConfigurationException](read.from(wrong))
    error.getMessage should include("value")
    error.getMessage should include("string")
    error.getCause shouldBe a[Avro4sDecodingException]
    Decoder[Count].decode(reader)(wrong) shouldBe Count()
    // Both the prepared type and a partially readable union allow fallback.
    read.from(row(AvroSchema[Int])) shouldBe Count()
    read.from(row(AvroSchema[Either[String, Int]])) shouldBe Count()
  }

  test("custom conversions run before a mismatch is reported") {
    given Decoder[Int] = Decoder[String].map(_.toInt)
    val writer = SchemaBuilder.record("Old").fields().requiredString("value").endRecord()
    val row = recordOf(writer, "value" -> "7")
    val decoder = Decoder[Count]
    for (policy <- List(DecodingPolicy.RejectConfigurationErrors, DecodingPolicy.Strict))
      decoder.withPolicy(policy).decode(AvroSchema[Count])(row) shouldBe Count(7)
  }

  test("an incompatible collection element type needs a failed value before rejection") {
    val writer = SchemaBuilder.record("Old").fields().name("value").`type`(AvroSchema[List[String]]).noDefault().endRecord()
    val read = Decoder[Counts].withPolicy(DecodingPolicy.RejectConfigurationErrors).decode(AvroSchema[Counts])
    read(recordOf(writer, "value" -> java.util.List.of[String]())) shouldBe Counts(Nil)
    intercept[Avro4sConfigurationException](read(recordOf(writer, "value" -> java.util.List.of("x"))))
  }

  test("a decimal needs scale information only when a value is present") {
    val checked = Decoder[Prices].withPolicy(DecodingPolicy.RejectConfigurationErrors)
    val none = Schema.create(Schema.Type.NULL)
    for (storage <- List(Schema.create(Schema.Type.BYTES), Schema.createFixed("Amount", null, "example", 2))) {
      val writer = SchemaBuilder.record("Prices").fields().name("value").`type`(Schema.createUnion(none, storage))
        .noDefault().endRecord()
      val bytes = rawBytes { out =>
        out.writeIndex(1)
        if (storage.getType == Schema.Type.BYTES) out.writeBytes(Array[Byte](1, 2)) else out.writeFixed(Array[Byte](1, 2))
      }
      direct(checked, writer, Array[Byte](0)) shouldBe Prices(None)
      intercept[Avro4sConfigurationException](direct(checked, writer, bytes))
      intercept[Avro4sConfigurationException](generic(checked, writer, bytes))
    }
  }

  test("strict Boolean and Byte reject explicit null, including mapped decoders, but Option keeps None") {
    def check[T](base: Decoder[T], tpe: Schema.Type, zero: T): Unit = {
      val nullable = Schema.createUnion(Schema.create(Schema.Type.NULL), Schema.create(tpe))
      for (schema <- List(nullable, Schema.create(Schema.Type.NULL))) {
        val bytes = if (schema.isUnion) Array[Byte](0) else Array.emptyByteArray
        for (decoder <- List(base, base.map(identity))) {
          decoder.decode(schema)(null) shouldBe zero
          direct(decoder, schema, bytes) shouldBe zero
          intercept[Avro4sDecodingException](decoder.strict.decode(schema)(null))
          intercept[Avro4sDecodingException](direct(decoder.strict, schema, bytes))
        }
        val optional = new com.sksamuel.avro4s.decoders.OptionDecoder[T](base).strict
        optional.decode(schema)(null) shouldBe None
        direct(optional, schema, bytes) shouldBe None
      }
    }
    check(Decoder[Boolean], Schema.Type.BOOLEAN, false)
    check(Decoder[Byte], Schema.Type.INT, 0.toByte)
  }

  test("strict null rejection reaches nested and lazy record fields without applying their defaults") {
    def check[T](decoder: Decoder[T], name: String, field: String, tpe: Schema.Type, zero: T): Unit = {
      val nullable = Schema.createUnion(Schema.create(Schema.Type.NULL), Schema.create(tpe))
      val schema = SchemaBuilder.record(name).fields().name(field).`type`(nullable).noDefault().endRecord()
      val record = recordOf(schema, field -> null)
      val bytes = binaryOf(schema, record)
      generic(decoder, schema, bytes) shouldBe zero
      direct(decoder, schema, bytes) shouldBe zero
      intercept[Avro4sDecodingException](generic(decoder.strict, schema, bytes))
      intercept[Avro4sDecodingException](direct(decoder.strict, schema, bytes))
      given Decoder[T] = decoder
      val lazyValues = Decoder[Seq[T]].strict.decode(Schema.createArray(schema))(LazyList(record))
      intercept[Avro4sDecodingException](lazyValues.head)
    }
    check(Decoder[NullableFlag], "NullableFlag", "flag", Schema.Type.BOOLEAN, NullableFlag(false))
    check(Decoder[NullableByte], "NullableByte", "value", Schema.Type.INT, NullableByte(0.toByte))
  }

  test("strict decoding still uses defaults for missing fields on both paths") {
    val missing = SchemaBuilder.record("Value").fields().endRecord()
    val record = recordOf(missing)
    strict.decode(schema)(record) shouldBe Value()
    generic(strict, missing, binaryOf(missing, record)) shouldBe Value()
    direct(strict, missing, binaryOf(missing, record)) shouldBe Value()
  }

  test("strict decoding reaches records nested in collections and cannot be hidden by an outer default") {
    val nestedSchema = AvroSchema[Nested]
    val valueSchema = nestedSchema.getField("values").schema().getElementType
    val record = recordOf(nestedSchema, "values" -> java.util.List.of(recordOf(valueSchema, "id" -> "invalid")))
    val bytes = binaryOf(nestedSchema, record)
    val decoder = Decoder[Nested]
    generic(decoder, nestedSchema, bytes) shouldBe Nested(List(Value()))
    direct(decoder, nestedSchema, bytes) shouldBe Nested(List(Value()))
    intercept[IllegalArgumentException](generic(decoder.strict, nestedSchema, bytes))
    intercept[IllegalArgumentException](direct(decoder.strict, nestedSchema, bytes))
  }

  test("lazy generic collections retain strict decoding when their elements are forced later") {
    val arraySchema = Schema.createArray(schema)
    val compatible = Decoder[Seq[Value]]
    val values = compatible.strict.decode(arraySchema)(LazyList(bad))
    values shouldBe a[LazyList[?]]
    intercept[IllegalArgumentException](values.head)
    compatible.decode(arraySchema)(LazyList(bad)).head shouldBe Value()
  }

  private val earlier = SchemaBuilder.record("Nested").fields().endRecord()
  private val later = AvroSchema[Nested]
  private def evolvedRow = recordOf(later, "values" -> java.util.List.of(bad))

  test("a strict lazy element prepares a newly encountered writer field in strict mode") {
    val read = Decoder[Seq[Nested]].strict.decode(Schema.createArray(earlier))
    val rows = read(LazyList(evolvedRow))
    intercept[IllegalArgumentException](rows.head)
    compatible.decode(schema)(bad) shouldBe Value()
  }

  test("a strict caller cannot change the cached policy of a compatible field decoder") {
    val read = Decoder[Nested].decode(earlier)
    val shared = new Decoder[Nested] {
      def decode(s: Schema): Any => Nested = read
    }
    val checked = shared.strict.decode(earlier)
    intercept[IllegalArgumentException](checked(evolvedRow))
    read(evolvedRow) shouldBe Nested(List(Value()))
    intercept[IllegalArgumentException](checked(evolvedRow))
  }

  test("a failed late preparation restores the enclosing strict policy") {
    val failure = new IllegalStateException("preparation failed")
    given Decoder[Int] = new Decoder[Int] {
      def decode(s: Schema): Any => Int = throw failure
    }
    val shared = Decoder[Count].decode(earlier)
    val record = recordOf(AvroSchema[Count], "value" -> 1)
    val decode = compatible.decode(schema)
    StrictDecoding {
      intercept[IllegalStateException](shared(record)) should be theSameInstanceAs failure
      intercept[IllegalArgumentException](decode(bad))
    }
    decode(bad) shouldBe Value()
  }

  test("a FromRecord first used inside a strict decoder remains compatible outside it") {
    val from = FromRecord[Value](schema)(using compatible)
    val checked = new Decoder[Value] {
      def decode(s: Schema): Any => Value = row => from.from(row.asInstanceOf[GenericData.Record])
    }.strict.decode(schema)
    intercept[IllegalArgumentException](checked(bad))
    from.from(bad) shouldBe Value()
  }

  test("a cached compatible decoder still prepares strict lazy values when requested") {
    val shared = new PreparedDecoder(Decoder[Deferred], later)
    val row = recordOf(later, "values" -> LazyList(bad))
    shared.decode(later)(row).values.head shouldBe Value()
    val checked = shared.strict.decode(later)(row)
    intercept[IllegalArgumentException](checked.values.head)
    shared.decode(later)(row).values.head shouldBe Value()
  }

  test("a strict first read cannot change a cached generic decoder") {
    val shared = new PreparedDecoder(compatible, schema)
    val bytes = binaryOf(schema, bad)
    intercept[IllegalArgumentException](generic(shared.strict, schema, bytes))
    generic(shared, schema, bytes) shouldBe Value()
  }

  test("a strict first read cannot change a cached direct reader") {
    val shared = new PreparedDecoder(compatible, schema)
    val bytes = binaryOf(schema, bad)
    intercept[IllegalArgumentException](direct(shared.strict, schema, bytes))
    direct(shared, schema, bytes) shouldBe Value()
  }

  for (fast <- List(true, false)) {
    test(s"a header-only data stream does not inherit strictness from the first read (fast=$fast)") {
      val out = new java.io.ByteArrayOutputStream()
      val data = AvroOutputStream.data(schema, Encoder.identity[GenericData.Record]).to(out).build()
      try data.write(List(bad, bad)) finally data.close()
      val previous = GenericData.get.isFastReaderEnabled
      GenericData.get.setFastReaderEnabled(fast)
      try {
        val input = AvroInputStream.data[Value](using compatible).from(out.toByteArray).build
        try {
          val rows = input.iterator
          intercept[IllegalArgumentException](StrictDecoding(rows.next()))
          rows.next() shouldBe Value()
          rows.hasNext shouldBe false
        } finally input.close()
      } finally GenericData.get.setFastReaderEnabled(previous)
    }
  }

  test("strict binary streams consume a failed record before reading the next one") {
    val bytes = binaryOf(schema, bad, recordOf(schema, "id" -> defaultId.toString))
    val stream = AvroInputStream.binary[Value](using strict).from(bytes).build(schema, schema)
    try {
      val values = stream.iterator
      intercept[IllegalArgumentException](values.next())
      values.next() shouldBe Value()
      values.hasNext shouldBe false
    } finally stream.close()
  }

  test("strict wrappers retain their policy after Java serialization") {
    val restored = RecordDecodingTest.roundTrip(strict)
    intercept[IllegalArgumentException](restored.decode(schema)(bad))
    intercept[IllegalArgumentException](direct(restored, schema, binaryOf(schema, bad)))
  }

  test("strict and compatible calls on different threads keep their own policies") {
    val barrier = new CyclicBarrier(2)
    given Decoder[Int] = new Decoder[Int] {
      def decode(schema: Schema): Any => Int = _ => {
        barrier.await(10, TimeUnit.SECONDS)
        throw new IllegalArgumentException("bad value")
      }
    }
    val decoder = Decoder[Count]
    val countSchema = AvroSchema[Count]
    val record = recordOf(countSchema, "value" -> 0)
    val pool = Executors.newFixedThreadPool(2)
    try {
      val strictCall = pool.submit(new Callable[Boolean] {
        def call(): Boolean = {
          intercept[IllegalArgumentException](decoder.strict.decode(countSchema)(record))
          true
        }
      })
      val compatibleCall = pool.submit(new Callable[Count] {
        def call(): Count = decoder.decode(countSchema)(record)
      })
      strictCall.get(15, TimeUnit.SECONDS) shouldBe true
      compatibleCall.get(15, TimeUnit.SECONDS) shouldBe Count()
    } finally pool.shutdownNow()
  }

  test("transient defaults run once per record instead of being memoized") {
    val transientSchema = SchemaBuilder.record("Transient").fields().requiredInt("id").endRecord()
    val decoder = Decoder[Transient]
    val record = recordOf(transientSchema, "id" -> 7)
    val bytes = binaryOf(transientSchema, record)
    val decode = decoder.decode(transientSchema)
    val reader = decoder.directReader(transientSchema)
    defaults = 0
    decode(record) shouldBe Transient(7, 1)
    decode(record) shouldBe Transient(7, 2)
    val in = org.apache.avro.io.DecoderFactory.get().binaryDecoder(bytes ++ bytes, null)
    reader.read(in) shouldBe Transient(7, 3)
    reader.read(in) shouldBe Transient(7, 4)
    defaults shouldBe 4
  }

  test("an enum symbol cannot construct a class with parameters but still constructs a singleton") {
    val enumSchema = SchemaBuilder.enumeration("Only").symbols("Only")
    val symbol = new GenericData.EnumSymbol(enumSchema, "Only")
    val textSchema = AvroSchema[Text]
    val error = intercept[Avro4sDecodingException](Decoder[Text].decode(textSchema)(symbol))
    error.getMessage should include("constructor parameters")
    Decoder[Only.type].decode(enumSchema)(symbol) shouldBe Only
  }
}
