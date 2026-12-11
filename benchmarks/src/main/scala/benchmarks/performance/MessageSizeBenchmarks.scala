package benchmarks.performance

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.kafka.GenericSerde
import org.apache.avro.Schema
import org.openjdk.jmh.annotations.*

import java.io.{ByteArrayOutputStream, OutputStream}
import java.nio.channels.{Channels, FileChannel}
import java.nio.file.{Files, Path, StandardOpenOption}

/**
  * Messages of one simple shape each, in several sizes. The `Message*Benchmarks` below
  * show costs that depend on the size of a message, which one representative payload
  * cannot show: long strings, small maps, writes to a file, and messages so small that
  * setting up a stream costs more than the message.
  *
  * Public API only, so the same file measures older versions too. Each typeclass is
  * summoned once here, because every summon expands the complete derivation inline.
  */
object MessageSizeFixtures {

  final case class TextMessage(id: Int, text: String)
  final case class CountersMessage(id: Int, counters: Map[String, Int])
  final case class PartsMessage(id: Int, parts: List[Array[Byte]])
  final case class TinyMessage(id: Long, name: String, active: Boolean)
  final case class BytesMessage(id: Int, payload: Array[Byte])

  val textSchemaFor: SchemaFor[TextMessage] = SchemaFor[TextMessage]
  val textEncoder: Encoder[TextMessage] = Encoder[TextMessage]
  val textDecoder: Decoder[TextMessage] = Decoder[TextMessage]

  val countersSchema: Schema = AvroSchema[CountersMessage]
  val countersEncoder: Encoder[CountersMessage] = Encoder[CountersMessage]

  val partsSchema: Schema = AvroSchema[PartsMessage]
  val partsEncoder: Encoder[PartsMessage] = Encoder[PartsMessage]

  val tinySchemaFor: SchemaFor[TinyMessage] = SchemaFor[TinyMessage]
  val tinyEncoder: Encoder[TinyMessage] = Encoder[TinyMessage]
  val tinyDecoder: Decoder[TinyMessage] = Decoder[TinyMessage]

  val bytesSchemaFor: SchemaFor[BytesMessage] = SchemaFor[BytesMessage]
  val bytesEncoder: Encoder[BytesMessage] = Encoder[BytesMessage]
  val bytesDecoder: Decoder[BytesMessage] = Decoder[BytesMessage]

  val tiny: TinyMessage = TinyMessage(123456789L, "login", true)

  /** Random ASCII letters and digits, the same ones in every run. */
  def text(length: Int): TextMessage = TextMessage(1, new scala.util.Random(7).alphanumeric.take(length).mkString)

  def counters(entries: Int): CountersMessage =
    CountersMessage(1, List.tabulate(entries)(i => s"counter-$i" -> i * 1000).toMap)

  def bytes(length: Int): BytesMessage = {
    val payload = new Array[Byte](length)
    new scala.util.Random(7).nextBytes(payload)
    BytesMessage(1, payload)
  }

  /** `length` bytes in four parts. They are cheap to encode, so writing them is what costs. */
  def parts(length: Int): PartsMessage = PartsMessage(1, bytes(length).payload.grouped(length / 4).toList)

  /** One message through a binary stream of its own. */
  def write[T](schema: Schema, encoder: Encoder[T], message: T): Array[Byte] = {
    val out = new ByteArrayOutputStream(64)
    val stream = AvroOutputStream.binary[T](schema, encoder).to(out).build()
    stream.write(message)
    stream.close()
    out.toByteArray
  }

  /** A binary stream for many messages. What it writes is dropped. */
  def openStream[T](schema: Schema, encoder: Encoder[T]): AvroOutputStream[T] =
    AvroOutputStream.binary[T](schema, encoder).to(OutputStream.nullOutputStream()).build()
}

/** One record with one ASCII string, on a stream that stays open. */
@State(Scope.Thread)
class MessageStringBenchmarks extends CodecBenchmarkParams {
  import MessageSizeFixtures.*

  @Param(Array("8", "32", "128", "1024", "20000"))
  var length: Int = _

  private var stream: AvroOutputStream[TextMessage] = _
  private var message: TextMessage = _

  @Setup(Level.Trial)
  def open(): Unit = {
    stream = openStream(textSchemaFor.schema, textEncoder)
    message = text(length)
  }

  @TearDown(Level.Trial)
  def close(): Unit = stream.close()

  @Benchmark def write(): Unit = stream.write(message)
}

/** One record with one map, on a stream that stays open. */
@State(Scope.Thread)
class MessageMapBenchmarks extends CodecBenchmarkParams {
  import MessageSizeFixtures.*

  @Param(Array("4", "8", "9"))
  var entries: Int = _

  private var stream: AvroOutputStream[CountersMessage] = _
  private var message: CountersMessage = _

  @Setup(Level.Trial)
  def open(): Unit = {
    stream = openStream(countersSchema, countersEncoder)
    message = counters(entries)
  }

  @TearDown(Level.Trial)
  def close(): Unit = stream.close()

  @Benchmark def write(): Unit = stream.write(message)
}

object MessageFileBenchmarks {
  final val RecordsPerCall = 64
}

/**
  * Records written to a file without a buffer, as a stream built with `to(path)` writes
  * them. Every write that reaches the file is a system call. Avro's encoder collects
  * small values in a buffer of 2 KiB, and passes a value of more than 512 bytes straight on.
  */
@State(Scope.Thread)
class MessageFileBenchmarks extends CodecBenchmarkParams {
  import MessageFileBenchmarks.*
  import MessageSizeFixtures.*

  // The encoded record is about ten bytes longer.
  @Param(Array("520", "800", "1300"))
  var size: Int = _

  private var path: Path = _
  private var file: FileChannel = _
  private var stream: AvroOutputStream[PartsMessage] = _
  private var message: PartsMessage = _

  @Setup(Level.Trial)
  def open(): Unit = {
    path = Files.createTempFile("avro4s-benchmark", ".avro")
    // Files.newOutputStream opens such a channel too. This one can go back to its start.
    file = FileChannel.open(path, StandardOpenOption.WRITE)
    stream = AvroOutputStream.binary[PartsMessage](partsSchema, partsEncoder).to(Channels.newOutputStream(file)).build()
    message = parts(size)
  }

  @TearDown(Level.Trial)
  def close(): Unit = {
    stream.close()
    Files.delete(path)
  }

  @Benchmark
  @OperationsPerInvocation(RecordsPerCall)
  def write(): Long = {
    // Every call overwrites the records of the last one, so the file stays small.
    file.position(0)
    var i = 0
    while (i < RecordsPerCall) {
      stream.write(message)
      i += 1
    }
    stream.flush()
    file.position()
  }
}

/** One stream per tiny message, as a request handler opens them. */
@State(Scope.Thread)
class MessageStreamBenchmarks extends CodecBenchmarkParams {
  import MessageSizeFixtures.*

  private val schema = tinySchemaFor.schema
  private val encoded = writeTiny()

  @Setup(Level.Trial)
  def checkFixtures(): Unit = require(readTiny() == tiny)

  @Benchmark def writeTiny(): Array[Byte] = MessageSizeFixtures.write(schema, tinyEncoder, tiny)

  @Benchmark def readTiny(): TinyMessage = {
    val in = AvroInputStream.binary[TinyMessage](using tinyDecoder).from(encoded).build(schema, schema)
    val message = in.iterator.next()
    in.close()
    message
  }
}

/** One Kafka message per call, in three sizes. */
@State(Scope.Thread)
class MessageSerdeBenchmarks extends CodecBenchmarkParams {
  import MessageSizeFixtures.*

  @Param(Array("tiny", "text-1k", "bytes-64k"))
  var shape: String = _

  private var serde: GenericSerde[AnyRef] = _
  private var message: AnyRef = _
  private var encoded: Array[Byte] = _

  @Setup(Level.Trial)
  def choose(): Unit = {
    val (chosen, value): (GenericSerde[?], AnyRef) = shape match {
      case "tiny" => (new GenericSerde[TinyMessage]()(using tinySchemaFor, tinyEncoder, tinyDecoder), tiny)
      case "text-1k" => (new GenericSerde[TextMessage]()(using textSchemaFor, textEncoder, textDecoder), text(1024))
      case "bytes-64k" => (new GenericSerde[BytesMessage]()(using bytesSchemaFor, bytesEncoder, bytesDecoder), bytes(64 * 1024))
    }
    // Every shape is a class, so one benchmark method can serve them all.
    serde = chosen.asInstanceOf[GenericSerde[AnyRef]]
    message = value
    encoded = serde.serialize("topic", message)
  }

  @Benchmark def serialize(): Array[Byte] = serde.serialize("topic", message)

  @Benchmark def deserialize(): AnyRef = serde.deserialize("topic", encoded)
}
