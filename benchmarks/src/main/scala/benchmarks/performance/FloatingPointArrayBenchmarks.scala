package benchmarks.performance

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.kafka.GenericSerde
import org.openjdk.jmh.annotations.*

object FloatingPointArrayBenchmarks {
  final case class Embedding(id: Long, values: Array[Float])
  final case class Samples(id: Long, values: Array[Double])
}

/** One complete record per Kafka call. The binary round trip also opens and closes both streams. */
@State(Scope.Thread)
class FloatingPointArrayBenchmarks extends CodecBenchmarkParams {
  import FloatingPointArrayBenchmarks.*

  @Param(Array("8", "128", "1024", "4096"))
  var size: Int = _

  private val embeddings = new GenericSerde[Embedding]()
  private val samples = new GenericSerde[Samples]()
  private val schema = AvroSchema[Embedding]
  private val encoder = Encoder[Embedding]
  private val decoder = Decoder[Embedding]
  private var embedding: Embedding = _
  private var sample: Samples = _
  private var floats: Array[Byte] = _
  private var doubles: Array[Byte] = _

  @Setup(Level.Trial)
  def setup(): Unit = {
    val random = new scala.util.Random(7)
    embedding = Embedding(123456789L, Array.fill(size)(random.nextFloat() - 0.5f))
    sample = Samples(987654321L, Array.fill(size)(random.nextGaussian()))
    floats = serializeFloats()
    doubles = serializeDoubles()
    val decoded = deserializeFloats()
    val measured = deserializeDoubles()
    val streamed = binaryRoundTrip()
    require(decoded.id == embedding.id && decoded.values.sameElements(embedding.values))
    require(measured.id == sample.id && measured.values.sameElements(sample.values))
    require(streamed.id == embedding.id && streamed.values.sameElements(embedding.values))
  }

  @Benchmark def serializeFloats(): Array[Byte] = embeddings.serialize("embeddings", embedding)
  @Benchmark def deserializeFloats(): Embedding = embeddings.deserialize("embeddings", floats)
  @Benchmark def serializeDoubles(): Array[Byte] = samples.serialize("samples", sample)
  @Benchmark def deserializeDoubles(): Samples = samples.deserialize("samples", doubles)

  @Benchmark def binaryRoundTrip(): Embedding = {
    val bytes = MessageSizeFixtures.write(schema, encoder, embedding)
    val in = AvroInputStream.binary[Embedding](using decoder).from(bytes).build(schema, schema)
    try in.iterator.next() finally in.close()
  }
}
