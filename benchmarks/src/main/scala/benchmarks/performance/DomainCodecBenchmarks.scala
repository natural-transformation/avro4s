package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.SchemaBuilder
import org.apache.avro.generic.{GenericData, GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.openjdk.jmh.annotations.*

import java.io.ByteArrayOutputStream

/**
  * Prepared codecs over the representative [[DomainFixtures.Order]] payload.
  *
  * `decodeOrder` reuses one generic record, as read by Avro's own reader. Avro
  * caches the String inside each Utf8, so that case measures codec overhead
  * without the unavoidable String payload. `decodeOrderBinary` reads a fresh
  * generic record on every call and therefore includes all allocations.
  */
@State(Scope.Thread)
class DomainCodecBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  private val encode = orderEncoder.encode(orderSchema)
  private val decode = orderDecoder.decode(orderSchema)
  private val writer = new GenericDatumWriter[Any](orderSchema)
  private val reader = new GenericDatumReader[Any](orderSchema)
  private val output = new ByteArrayOutputStream(1024)
  private val binaryEncoder = EncoderFactory.get().binaryEncoder(output, null)
  private val bytes = encodeOrderBinary()
  private var binaryDecoder = DecoderFactory.get().binaryDecoder(bytes, null)
  private val generic = reader.read(null, DecoderFactory.get().binaryDecoder(bytes, null))

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    require(decode(encode(order)) == order)
    require(decode(generic) == order)
    require(decodeOrderBinary() == order)
  }

  @Benchmark def encodeOrder(): AnyRef = encode(order)
  @Benchmark def decodeOrder(): Order = decode(generic)

  @Benchmark def encodeOrderBinary(): Array[Byte] = {
    output.reset()
    writer.write(encode(order), binaryEncoder)
    binaryEncoder.flush()
    output.toByteArray
  }

  @Benchmark def decodeOrderBinary(): Order = {
    binaryDecoder = DecoderFactory.get().binaryDecoder(bytes, binaryDecoder)
    decode(reader.read(null, binaryDecoder))
  }

  // The direct path writes the same bytes without building the generic record.
  private val directWriter = orderEncoder.directWriter(orderSchema)

  @Setup(Level.Trial)
  def checkDirect(): Unit = require(java.util.Arrays.equals(encodeOrderBinaryDirect(), bytes))

  @Benchmark def encodeOrderBinaryDirect(): Array[Byte] = {
    output.reset()
    directWriter.write(order, binaryEncoder)
    binaryEncoder.flush()
    output.toByteArray
  }
}

/** Records beyond the TupleN limit, and records written with an older schema. */
@State(Scope.Thread)
class WideAndEvolvedCodecBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  private val wideEncode = wide30Encoder.encode(wide30Schema)
  private val wideDecode = wide30Decoder.decode(wide30Schema)
  private val wideRecord = wideEncode(wide30)

  // The writer swapped the two fields and did not know the `added` field.
  private val olderSchema = SchemaBuilder.record(evolvedSchema.getName).namespace(evolvedSchema.getNamespace)
    .fields().requiredString("second").requiredInt("first").endRecord()
  private val olderRecord = {
    val record = new GenericData.Record(olderSchema)
    record.put("second", "bravo")
    record.put("first", 1001)
    record
  }
  private val evolvedDecode = evolvedDecoder.decode(evolvedSchema)

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    require(wideDecode(wideRecord) == wide30)
    require(evolvedDecode(olderRecord) == Evolved(1001, "bravo", 7))
  }

  @Benchmark def encodeWide30(): AnyRef = wideEncode(wide30)
  @Benchmark def decodeWide30(): Wide30 = wideDecode(wideRecord)
  @Benchmark def decodeOlderWriterSchema(): Evolved = evolvedDecode(olderRecord)
}

/**
  * Work done before the first value: schema derivation and codec preparation.
  * Applications that do not hold on to prepared codecs pay this per message.
  */
@State(Scope.Thread)
class DomainPreparationBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    require(deriveSchema() == orderSchema)
    require(prepareDecoder()(prepareEncoder()(order)) == order)
  }

  @Benchmark def deriveSchema(): org.apache.avro.Schema = SchemaFor[Order].schema
  @Benchmark def prepareEncoder(): Order => AnyRef = orderEncoder.encode(orderSchema)
  @Benchmark def prepareDecoder(): Any => Order = orderDecoder.decode(orderSchema)

  /** The direct writer that binary and data streams prepare instead of the encode function. */
  @Benchmark def prepareDirectWriter(): DirectWriter[Order] = orderEncoder.directWriter(orderSchema)
}
