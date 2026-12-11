package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.openjdk.jmh.annotations.*

import java.io.ByteArrayOutputStream
import java.util.UUID

/** Repeated references and separate equal values must produce the same bytes. */
@State(Scope.Thread)
class ReferenceGraphBenchmarks extends CodecBenchmarkParams {
  import RecordCodecFixtures.*

  @Param(Array("shared", "separate"))
  var references: String = _

  private val schema = AvroSchema[Nested]
  private val writer = Encoder[Nested].directWriter(schema)
  private val reader = Decoder[Nested].directReader(schema)
  private val buffer = new ByteArrayOutputStream(256)
  private val out = EncoderFactory.get().binaryEncoder(buffer, null)
  private var record: Nested = _

  @Setup(Level.Trial)
  def check(): Unit = {
    val shared = Nested(flat, flat, wide)
    val separate = Nested(flat.copy(), flat.copy(), wide)
    require((shared.left eq shared.right) && (separate.left ne separate.right))
    record = shared
    encode()
    val bytes = buffer.toByteArray
    record = separate
    encode()
    require(bytes.sameElements(buffer.toByteArray))
    require(reader.read(DecoderFactory.get.binaryDecoder(bytes, null)) == separate)
    if (references == "shared") record = shared
  }

  @Benchmark def encode(): Int = {
    buffer.reset()
    writer.write(record, out)
    out.flush()
    buffer.size()
  }
}

@State(Scope.Thread)
class UuidStreamBenchmarks extends CodecBenchmarkParams {
  private val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
  private val buffer = new ByteArrayOutputStream(64)
  private val stream = AvroOutputStream.binary[UUID].to(buffer).build()

  @Setup(Level.Trial)
  def check(): Unit = {
    require(write() == 37)
    require(new String(buffer.toByteArray, 1, 36, java.nio.charset.StandardCharsets.US_ASCII) == uuid.toString)
  }

  @Benchmark def write(): Int = {
    buffer.reset()
    stream.write(uuid)
    stream.flush()
    buffer.size()
  }
}
