package benchmarks.performance

import com.sksamuel.avro4s.*
import org.openjdk.jmh.annotations.*

/**
  * Cost of `encoder.encode(schema)` for records whose fields are all primitives or records.
  * Unlike `DomainPreparationBenchmarks.prepareEncoder`, no union, enum, option or string
  * encoder is prepared, so these cases isolate the record encoder's own preparation work.
  */
@State(Scope.Thread)
class RecordPreparationBenchmarks extends CodecBenchmarkParams {
  import RecordCodecFixtures.*

  private val flatSchema = AvroSchema[Flat]
  private val wideSchema = AvroSchema[Wide]
  private val nestedSchema = AvroSchema[Nested]
  private val flatEncoder = Encoder[Flat]
  private val wideEncoder = Encoder[Wide]
  private val nestedEncoder = Encoder[Nested]

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    require(prepareNestedEncoder()(nested) == Encoder[Nested].encode(nestedSchema)(nested))
  }

  @Benchmark def prepareFlatEncoder(): Flat => AnyRef = flatEncoder.encode(flatSchema)
  @Benchmark def prepareWideEncoder(): Wide => AnyRef = wideEncoder.encode(wideSchema)
  @Benchmark def prepareNestedEncoder(): Nested => AnyRef = nestedEncoder.encode(nestedSchema)
}
