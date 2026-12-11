package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.io.EncoderFactory
import org.openjdk.jmh.annotations.*
import java.io.ByteArrayOutputStream

/** Compare unboxed field reads with the existing prepared direct writer. */
@State(Scope.Thread)
class PrimitiveWriterBenchmarks extends CodecBenchmarkParams {
  import RecordCodecFixtures.*

  private val bytes = new ByteArrayOutputStream(256)
  private val out = EncoderFactory.get().binaryEncoder(bytes, null)
  private val regularFlat = Encoder[Flat].directWriter(AvroSchema[Flat])
  private val specializedFlat = PrimitiveWriter.derived[Flat]
  private val regularWide = Encoder[Wide].directWriter(AvroSchema[Wide])
  private val specializedWide = PrimitiveWriter.derived[Wide]

  private def write[T](value: T, writer: DirectWriter[T]): Int = {
    bytes.reset()
    writer.write(value, out)
    out.flush()
    bytes.size()
  }

  private def compare[T](value: T, ordinary: DirectWriter[T], specialized: DirectWriter[T]): Unit = {
    write(value, ordinary)
    val baseline = bytes.toByteArray
    write(value, specialized)
    require(bytes.toByteArray.sameElements(baseline))
  }

  @Setup(Level.Trial)
  def check(): Unit = {
    compare(flat, regularFlat, specializedFlat)
    compare(Flat(Int.MinValue, Long.MaxValue, -0.0, false), regularFlat, specializedFlat)
    compare(wide, regularWide, specializedWide)
    compare(wide.copy(a = Long.MinValue, l = -1L), regularWide, specializedWide)
  }

  @Benchmark def derivedFlat(): Int = write(flat, regularFlat)
  @Benchmark def unboxedFlat(): Int = write(flat, specializedFlat)
  @Benchmark def derivedWide(): Int = write(wide, regularWide)
  @Benchmark def unboxedWide(): Int = write(wide, specializedWide)
}
