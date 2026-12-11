package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.file.{DataFileStream, DataFileWriter}
import org.apache.avro.generic.{GenericData, GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.openjdk.jmh.annotations.*

import java.io.{ByteArrayInputStream, ByteArrayOutputStream}

/**
  * The parts of a one-message stream, measured one by one.
  *
  * Each method allocates one part of what `BinaryStreamBenchmarks.*Single` and
  * `KafkaSerdeBenchmarks` allocate per call. The sum explains where the bytes go.
  */
@State(Scope.Thread)
class StreamSetupBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  private val bytes: Array[Byte] = {
    val out = new ByteArrayOutputStream(512)
    val stream = AvroOutputStream.binary[Order](orderSchema, orderEncoder).to(out).build()
    stream.write(order)
    stream.close()
    out.toByteArray
  }
  private val encodeOrder = orderEncoder.encode(orderSchema)
  private val decodeOrder = orderDecoder.decode(orderSchema)
  private val record = encodeOrder(order)
  private val writer = new GenericDatumWriter[Any](orderSchema)

  /** Codec preparation of the encoder, done by every output stream. */
  @Benchmark def prepareEncoder(): AnyRef = orderEncoder.encode(orderSchema)

  /** Codec preparation of the decoder, done by every input stream. */
  @Benchmark def prepareDecoder(): AnyRef = orderDecoder.decode(orderSchema)

  /** Avro's buffered binary encoder over an output stream. */
  @Benchmark def bufferedEncoder(): AnyRef = EncoderFactory.get().binaryEncoder(new ByteArrayOutputStream(512), null)

  /** Avro's buffered binary decoder over an input stream. */
  @Benchmark def streamDecoder(): AnyRef = DecoderFactory.get().binaryDecoder(new ByteArrayInputStream(bytes), null)

  /** Avro's binary decoder that reads the array in place. */
  @Benchmark def arrayDecoder(): AnyRef = DecoderFactory.get().binaryDecoder(bytes, null)

  @Benchmark def datumWriter(): AnyRef = new GenericDatumWriter[Any](orderSchema)

  @Benchmark def datumReader(): AnyRef = new GenericDatumReader[Any](orderSchema, orderSchema, GenericData.get)

  /** One record written with a prepared function and a shared datum writer. */
  @Benchmark def encodeAndWrite(): Array[Byte] = {
    val out = new ByteArrayOutputStream(512)
    val enc = EncoderFactory.get().binaryEncoder(out, null)
    writer.write(encodeOrder(order), enc)
    enc.flush()
    out.toByteArray
  }

  /** One record read in place with a prepared function and a new datum reader. */
  @Benchmark def readAndDecode(): Order = {
    val reader = new GenericDatumReader[Any](orderSchema, orderSchema, GenericData.get)
    decodeOrder(reader.read(null, DecoderFactory.get().binaryDecoder(bytes, null)))
  }

  /** The prepared encode function alone: the per-record codec cost. */
  @Benchmark def encodeOnly(): AnyRef = encodeOrder(order)

  /** The datum writer alone, over a buffered encoder. */
  @Benchmark def writeOnly(): Array[Byte] = {
    val out = new ByteArrayOutputStream(512)
    val enc = EncoderFactory.get().binaryEncoder(out, null)
    writer.write(record, enc)
    enc.flush()
    out.toByteArray
  }

  /** A copy of one encoded message: 16 B header plus the message length, padded to 8. */
  @Benchmark def copyMessage(): Array[Byte] = java.util.Arrays.copyOf(bytes, bytes.length)

  /** Opening and closing an empty Avro container: header, sync marker and block buffers. */
  @Benchmark def dataWriterSetup(): Int = {
    val out = new ByteArrayOutputStream(64 * 1024)
    val writer = new DataFileWriter[Any](new GenericDatumWriter[Any](orderSchema))
    writer.create(orderSchema, out)
    writer.close()
    out.size()
  }

  /** Opening an Avro container: reads and parses the header schema. */
  @Benchmark def dataReaderSetup(): AnyRef = {
    val in = new DataFileStream[Any](new ByteArrayInputStream(container), new GenericDatumReader[Any]())
    val schema = in.getSchema
    in.close()
    schema
  }

  private lazy val container: Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.data[Order](orderSchema, orderEncoder).to(out).build()
    stream.write(order)
    stream.close()
    out.toByteArray
  }
}
