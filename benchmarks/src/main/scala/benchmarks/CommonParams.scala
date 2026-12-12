package benchmarks

import java.io.InputStream
import java.util
import java.util.concurrent.TimeUnit

import org.openjdk.jmh.annotations._

@State(Scope.Thread)
@Warmup(iterations = 10, time = 1, timeUnit = TimeUnit.SECONDS)
@Measurement(iterations = 10, time = 1, timeUnit = TimeUnit.SECONDS)
// Use the same heap as CodecBenchmarkParams and the supported JDK's defaults.
// Only these benchmark forks deserialize the four checked-in generated classes.
@Fork(value = 1, jvmArgs = Array("-Xms512m", "-Xmx512m",
  "-Dorg.apache.avro.SERIALIZABLE_CLASSES=benchmarks.record.generated.RecordWithUnionAndTypeField,benchmarks.record.generated.AttributeValue.Empty,benchmarks.record.generated.AttributeValue.Invalid,benchmarks.record.generated.AttributeValue.ValidInt"))
@BenchmarkMode(Array(Mode.Throughput))
@OutputTimeUnit(TimeUnit.SECONDS)
abstract class CommonParams {
  def bytes(in: InputStream): Array[Byte] = try {
    val step = 8192
    var buf = new Array[Byte](step)
    var pos, n = 0
    while ({
      if (pos + step > buf.length) buf = util.Arrays.copyOf(buf, buf.length << 1)
      n = in.read(buf, pos, step)
      n != -1
    }) pos += n
    if (pos != buf.length) buf = util.Arrays.copyOf(buf, pos)
    buf
  } finally in.close()
}
