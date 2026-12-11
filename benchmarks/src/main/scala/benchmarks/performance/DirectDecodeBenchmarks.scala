package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.generic.{GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.{BinaryDecoder, DecoderFactory, EncoderFactory}
import org.openjdk.jmh.annotations.*

import java.io.ByteArrayOutputStream

/**
  * Direct binary decoding next to its generic references:
  * `DomainCodecBenchmarks.decodeOrderBinary` and `RecordBinaryBenchmarks.decodeBinary`.
  * Both sides reuse one BinaryDecoder over the same bytes, so only decoding is measured.
  */
@State(Scope.Thread)
class DirectDecodeBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  private val orderReader = orderDecoder.directReader(orderSchema)
  private val orderBytes = {
    val output = new ByteArrayOutputStream(1024)
    val encoder = EncoderFactory.get().binaryEncoder(output, null)
    new GenericDatumWriter[Any](orderSchema).write(orderEncoder.encode(orderSchema)(order), encoder)
    encoder.flush()
    output.toByteArray
  }
  private var binaryDecoder: BinaryDecoder = DecoderFactory.get().binaryDecoder(orderBytes, null)

  @Setup(Level.Trial)
  def checkFixture(): Unit = require(decodeOrderDirect() == order)

  /** The direct counterpart of `DomainCodecBenchmarks.decodeOrderBinary`. */
  @Benchmark def decodeOrderDirect(): Order = {
    binaryDecoder = DecoderFactory.get().binaryDecoder(orderBytes, binaryDecoder)
    orderReader.read(binaryDecoder)
  }

  /** Preparation cost, paid once per stream: the generic decode function. */
  @Benchmark def prepareOrderDecode(): AnyRef = orderDecoder.decode(orderSchema)

  /**
    * Preparation of the direct reader, as a stream does it: once per stream. Nothing
    * prepared is kept in the decoder, so every call prepares the whole reader tree.
    * Compare with `prepareOrderDecode` and `DomainPreparationBenchmarks.prepareDecoder`.
    */
  @Benchmark def prepareOrderDirect(): AnyRef = orderDecoder.directReader(orderSchema)
}

/** The direct counterpart of `RecordBinaryBenchmarks.decodeBinary`, on the same primitive-only fixture. */
@State(Scope.Thread)
class RecordBinaryDirectBenchmarks extends CodecBenchmarkParams {
  import RecordCodecFixtures.*

  private val schema = AvroSchema[Nested]
  private val encode = Encoder[Nested].encode(schema)
  private val reader = Decoder[Nested].directReader(schema)
  private val bytes = {
    val output = new ByteArrayOutputStream(512)
    val encoder = EncoderFactory.get().binaryEncoder(output, null)
    new GenericDatumWriter[Any](schema).write(encode(nested), encoder)
    encoder.flush()
    output.toByteArray
  }
  private var binaryDecoder: BinaryDecoder = DecoderFactory.get().binaryDecoder(bytes, null)

  @Setup(Level.Trial)
  def checkFixture(): Unit = require(decodeBinaryDirect() == nested)

  @Benchmark def decodeBinaryDirect(): Nested = {
    binaryDecoder = DecoderFactory.get().binaryDecoder(bytes, binaryDecoder)
    reader.read(binaryDecoder)
  }
}

/**
  * A record beyond the TupleN limit (30 Long fields), read from bytes:
  * the generic path (Avro's reader, then the decode function) next to the direct reader.
  */
@State(Scope.Thread)
class WideDirectDecodeBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  private val decode = wide30Decoder.decode(wide30Schema)
  private val reader = new GenericDatumReader[Any](wide30Schema)
  private val direct = wide30Decoder.directReader(wide30Schema)
  private val bytes = {
    val output = new ByteArrayOutputStream(512)
    val encoder = EncoderFactory.get().binaryEncoder(output, null)
    new GenericDatumWriter[Any](wide30Schema).write(wide30Encoder.encode(wide30Schema)(wide30), encoder)
    encoder.flush()
    output.toByteArray
  }
  private var binaryDecoder: BinaryDecoder = DecoderFactory.get().binaryDecoder(bytes, null)

  @Setup(Level.Trial)
  def checkFixture(): Unit = {
    require(decodeWide30Binary() == wide30)
    require(decodeWide30Direct() == wide30)
  }

  @Benchmark def decodeWide30Binary(): Wide30 = {
    binaryDecoder = DecoderFactory.get().binaryDecoder(bytes, binaryDecoder)
    decode(reader.read(null, binaryDecoder))
  }

  @Benchmark def decodeWide30Direct(): Wide30 = {
    binaryDecoder = DecoderFactory.get().binaryDecoder(bytes, binaryDecoder)
    direct.read(binaryDecoder)
  }
}
