package benchmarks.performance

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.kafka.GenericSerde
import org.openjdk.jmh.annotations.*
import org.openjdk.jmh.infra.Blackhole

import java.io.ByteArrayOutputStream

object StreamFixtures {
  import DomainFixtures.*

  /** Records written by one long-lived stream. */
  val batchSize: Int = 64

  // Vary a few fields so the batch is not 64 references to one value.
  val batch: Vector[Order] = Vector.tabulate(batchSize) { i =>
    order.copy(customer = s"customer-$i", loyaltyPoints = 120045L + i, notes = if (i % 2 == 0) None else Some(s"note-$i"))
  }
}

/**
  * The public stream API over the representative payload.
  *
  * `*Batch` cases amortise stream construction over 64 records, as a file or
  * socket writer would. `*Single` cases build one stream per message, as the
  * Kafka serde and many request handlers do.
  */
@State(Scope.Thread)
class BinaryStreamBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*
  import StreamFixtures.*

  private val output = new ByteArrayOutputStream(64 * 1024)
  private val batchStream = AvroOutputStream.binary[Order](orderSchema, orderEncoder).to(output).build()
  private val batchBytes = { writeBatch(); output.toByteArray }
  private val singleBytes = writeSingle()

  private def reader(bytes: Array[Byte]): AvroInputStream[Order] =
    AvroInputStream.binary[Order](using orderDecoder).from(bytes).build(orderSchema, orderSchema)

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    val in = reader(batchBytes)
    require(in.iterator.toVector == batch)
    in.close()
    require(readSingle() == order)
  }

  @Benchmark def writeBatch(): Int = {
    output.reset()
    var i = 0
    while (i < batchSize) {
      batchStream.write(batch(i))
      i += 1
    }
    batchStream.flush()
    output.size()
  }

  @Benchmark def readBatch(blackhole: Blackhole): Unit = {
    val in = reader(batchBytes)
    val values = in.iterator
    while (values.hasNext) blackhole.consume(values.next())
    in.close()
  }

  @Benchmark def writeSingle(): Array[Byte] = {
    val out = new ByteArrayOutputStream(512)
    val stream = AvroOutputStream.binary[Order](orderSchema, orderEncoder).to(out).build()
    stream.write(order)
    stream.close()
    out.toByteArray
  }

  @Benchmark def readSingle(): Order = {
    val in = reader(singleBytes)
    val value = in.iterator.next()
    in.close()
    value
  }
}

/** Avro container files: the schema travels with the data. */
@State(Scope.Thread)
class DataStreamBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*
  import StreamFixtures.*

  private val batchBytes = writeBatch()

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    val in = AvroInputStream.data[Order](using orderDecoder).from(batchBytes).build
    require(in.iterator.toVector == batch)
    in.close()
  }

  @Benchmark def writeBatch(): Array[Byte] = {
    val out = new ByteArrayOutputStream(64 * 1024)
    val stream = AvroOutputStream.data[Order](orderSchema, orderEncoder).to(out).build()
    var i = 0
    while (i < batchSize) {
      stream.write(batch(i))
      i += 1
    }
    stream.close()
    out.toByteArray
  }

  /** The reader takes the writer schema from the file header. */
  @Benchmark def readBatchEmbeddedSchema(blackhole: Blackhole): Unit = {
    val in = AvroInputStream.data[Order](using orderDecoder).from(batchBytes).build
    val values = in.iterator
    while (values.hasNext) blackhole.consume(values.next())
    in.close()
  }

  /** The caller supplies both schemas, so the decoder can be prepared once. */
  @Benchmark def readBatchGivenSchema(blackhole: Blackhole): Unit = {
    val in = AvroInputStream.data[Order](using orderDecoder).from(batchBytes).build(orderSchema, orderSchema)
    val values = in.iterator
    while (values.hasNext) blackhole.consume(values.next())
    in.close()
  }
}

/** One Kafka message per call, through the serde shipped in avro4s-kafka. */
@State(Scope.Thread)
class KafkaSerdeBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  private val serde = new GenericSerde[Order]()(using orderSchemaFor, orderEncoder, orderDecoder)
  private val bytes = serialize()

  @Setup(Level.Trial)
  def checkFixtures(): Unit = require(deserialize() == order)

  @Benchmark def serialize(): Array[Byte] = serde.serialize("orders", order)
  @Benchmark def deserialize(): Order = serde.deserialize("orders", bytes)
}
