package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, GenericDatumReader, GenericDatumWriter, GenericRecord, IndexedRecord}
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.openjdk.jmh.annotations.*

import java.io.ByteArrayOutputStream
import scala.jdk.CollectionConverters.*

// Fixtures for the shapes listed under "Broaden benchmark coverage" in
// docs/PENDING_WORK.md: records past the 22-field tuple limit, sealed traits,
// options and evolving writer schemas. Every fixture is checked in trial setup.
object CoverageFixtures {
  // 30 fields of mixed primitive and string types: beyond Tuple22, so Magnolia
  // constructs through TupleXXL / array paths rather than a fixed-arity tuple.
  case class Wide30(
    f01: Long, f02: Int, f03: String, f04: Double, f05: Boolean,
    f06: Long, f07: Int, f08: String, f09: Double, f10: Boolean,
    f11: Long, f12: Int, f13: String, f14: Double, f15: Boolean,
    f16: Long, f17: Int, f18: String, f19: Double, f20: Boolean,
    f21: Long, f22: Int, f23: String, f24: Double, f25: Boolean,
    f26: Long, f27: Int, f28: String, f29: Double, f30: Boolean
  )

  val wide30: Wide30 = Wide30(
    1001L, 1002, "f03", 10.04, true,
    1006L, 1007, "f08", 10.09, false,
    1011L, 1012, "f13", 10.14, true,
    1016L, 1017, "f18", 10.19, false,
    1021L, 1022, "f23", 10.24, true,
    1026L, 1027, "f28", 10.29, false
  )

  // Sealed trait of records (Avro union of records) and of case objects (Avro enum).
  sealed trait Shape
  // Every branch has the same payload, so "first" and "last" differ only in
  // union position.
  case class Circle(radius: Double) extends Shape
  case class Square(side: Double) extends Shape
  case class Hexagon(side: Double) extends Shape

  sealed trait Colour
  case object Red extends Colour
  case object Green extends Colour
  case object Blue extends Colour

  case class Drawing(id: Long, shape: Shape, colour: Colour)

  val drawings: Map[String, Drawing] = Map(
    "first" -> Drawing(1L, Circle(1.5), Red),
    "last" -> Drawing(3L, Hexagon(3.0), Blue)
  )

  case class Point(x: Int, y: Int)
  case class Optionals(id: Long, count: Option[Int], label: Option[String],
                       point: Option[Point], shape: Option[Shape])

  val optionals: Map[String, Optionals] = Map(
    "some" -> Optionals(1L, Some(42), Some("label"), Some(Point(3, 4)), Some(Square(2.0))),
    "none" -> Optionals(1L, None, None, None, None)
  )

  // Evolving writer schemas. The reader is the current case class; older writers
  // lack the defaulted fields, and a reordered writer has the same fields in a
  // different order.
  case class Account(id: Long, name: String, score: Double,
                     tags: List[String] = Nil, nickname: Option[String] = None,
                     active: Boolean = true)

  val readerSchema: Schema = AvroSchema[Account]

  val v1WriterSchema: Schema = SchemaBuilder.record(readerSchema.getName)
    .namespace(readerSchema.getNamespace).fields()
    .requiredLong("id").requiredString("name").requiredDouble("score")
    .endRecord()

  val reorderedWriterSchema: Schema = {
    val fields = readerSchema.getFields.asScala.reverse.map(f =>
      new Schema.Field(f.name(), f.schema(), f.doc(), f.defaultVal()))
    Schema.createRecord(readerSchema.getName, readerSchema.getDoc,
      readerSchema.getNamespace, false, fields.asJava)
  }

  val currentAccount: Account = Account(7L, "current", 9.5, List("a", "b"), Some("cur"), false)
  val v1Account: Account = Account(7L, "older", 9.5)

  def v1Record: GenericRecord = {
    val record = new GenericData.Record(v1WriterSchema)
    record.put("id", v1Account.id)
    record.put("name", v1Account.name)
    record.put("score", v1Account.score)
    record
  }

  // All evolution fixtures use GenericData.Record, so the cases differ only in
  // writer schema and not in record class.
  def asGenericRecord(current: IndexedRecord): GenericRecord = {
    val record = new GenericData.Record(current.getSchema)
    current.getSchema.getFields.asScala.foreach(f => record.put(f.pos(), current.get(f.pos())))
    record
  }

  def reorderedRecord(current: IndexedRecord): GenericRecord = {
    val record = new GenericData.Record(reorderedWriterSchema)
    readerSchema.getFields.asScala.foreach(f => record.put(f.name(), current.get(f.pos())))
    record
  }

  def toBytes(schema: Schema, datum: Any): Array[Byte] = {
    val output = new ByteArrayOutputStream(256)
    val encoder = EncoderFactory.get().binaryEncoder(output, null)
    new GenericDatumWriter[Any](schema).write(datum, encoder)
    encoder.flush()
    output.toByteArray
  }
}

@State(Scope.Thread)
class WideRecordBenchmarks extends CodecBenchmarkParams {
  import CoverageFixtures.*

  private val schema = AvroSchema[Wide30]
  private val encode = Encoder[Wide30].encode(schema)
  private val decode = Decoder[Wide30].decode(schema)
  private val record = encode(wide30)

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    require(schema.getFields.size == 30)
    require(decode(record) == wide30)
  }

  @Benchmark def encodeWide30(): AnyRef = encode(wide30)
  @Benchmark def decodeWide30(): Wide30 = decode(record)
}

@State(Scope.Thread)
class SealedTraitBenchmarks extends CodecBenchmarkParams {
  import CoverageFixtures.*

  // "first" selects the first union branch and enum symbol, "last" the last.
  // Decoding looks branches up by schema name; encoding searches subtypes in order.
  @Param(Array("first", "last"))
  var branch: String = ""

  private val schema = AvroSchema[Drawing]
  private val encode = Encoder[Drawing].encode(schema)
  private val decode = Decoder[Drawing].decode(schema)
  private var drawing: Drawing = _
  private var record: Any = _

  @Setup(Level.Trial)
  def setup(): Unit = {
    drawing = drawings(branch)
    record = encode(drawing)
    require(decode(record) == drawing)
  }

  @Benchmark def encodeSealed(): AnyRef = encode(drawing)
  @Benchmark def decodeSealed(): Drawing = decode(record)
}

@State(Scope.Thread)
class OptionBenchmarks extends CodecBenchmarkParams {
  import CoverageFixtures.*

  @Param(Array("some", "none"))
  var presence: String = ""

  private val schema = AvroSchema[Optionals]
  private val encode = Encoder[Optionals].encode(schema)
  private val decode = Decoder[Optionals].decode(schema)
  private var value: Optionals = _
  private var record: Any = _

  @Setup(Level.Trial)
  def setup(): Unit = {
    value = optionals(presence)
    record = encode(value)
    require(decode(record) == value)
  }

  @Benchmark def encodeOptions(): AnyRef = encode(value)
  @Benchmark def decodeOptions(): Optionals = decode(record)
}

@State(Scope.Thread)
class SchemaEvolutionBenchmarks extends CodecBenchmarkParams {
  import CoverageFixtures.*

  private val encode = Encoder[Account].encode(readerSchema)
  private val accountDecoder = Decoder[Account]
  private val decode = accountDecoder.decode(readerSchema)
  private val fromRecord = FromRecord[Account](readerSchema)
  private val currentRecord = asGenericRecord(encode(currentAccount).asInstanceOf[IndexedRecord])
  private val olderRecord = v1Record
  private val reordered = reorderedRecord(currentRecord)
  private val v1Bytes = toBytes(v1WriterSchema, olderRecord)
  private val resolvingReader = new GenericDatumReader[Any](v1WriterSchema, readerSchema)
  private var binaryDecoder = DecoderFactory.get().binaryDecoder(v1Bytes, null)
  private var toggle = false

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    require(decode(currentRecord) == currentAccount)
    require(decode(olderRecord) == v1Account)
    require(decode(reordered) == currentAccount)
    require(decodeResolvedBinary() == v1Account)
    require(decodeEvolvedMessage() == v1Account)
    // The wrapper must give the same answers whichever writer it sees first.
    require(fromRecord.from(olderRecord) == v1Account)
    require(fromRecord.from(currentRecord) == currentAccount)
  }

  // Control: the writer schema is the reader schema.
  @Benchmark def decodeMatchingWriter(): Account = decode(currentRecord)

  // An older writer without the defaulted fields: defaults are filled in.
  @Benchmark def decodeOlderWriter(): Account = decode(olderRecord)

  // Same fields as the reader, in a different order: positional access is unsafe.
  @Benchmark def decodeReorderedWriter(): Account = decode(reordered)

  // Records from the current and the older writer interleaved through one
  // prepared decoder, as on a topic that is mid-migration. The strict A/B
  // pattern is easy for the branch predictor; real traffic is less regular.
  @Benchmark def decodeAlternatingWriters(): Account = {
    toggle = !toggle
    decode(if (toggle) olderRecord else currentRecord)
  }

  // Avro's own writer-to-reader resolution of v1 bytes, then avro4s decoding.
  @Benchmark def decodeResolvedBinary(): Account = {
    binaryDecoder = DecoderFactory.get().binaryDecoder(v1Bytes, binaryDecoder)
    decode(resolvingReader.read(null, binaryDecoder))
  }

  // One stream per message, including schema resolution and the three reader defaults.
  @Benchmark def decodeEvolvedMessage(): Account = {
    val input = AvroInputStream.binary[Account](using accountDecoder).from(v1Bytes).build(v1WriterSchema, readerSchema)
    try input.iterator.next() finally input.close()
  }
}
