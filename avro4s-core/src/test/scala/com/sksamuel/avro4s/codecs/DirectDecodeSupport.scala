package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Conversion, Schema}
import org.apache.avro.generic.{GenericData, GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.{BinaryDecoder, DecoderFactory, EncoderFactory, Encoder as AvroEncoder}

import java.io.ByteArrayOutputStream

/** Helpers that run the generic and the direct decoding path over the same bytes. */
object DirectDecodeSupport {

  /** Writes a value with the generic encoder path. A small block size splits arrays and maps into blocks. */
  def write[T](encoder: Encoder[T], schema: Schema, value: T, blockSize: Int = 0): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val avro =
      if (blockSize > 0) new EncoderFactory().configureBlockSize(blockSize).blockingBinaryEncoder(out, null)
      else EncoderFactory.get().binaryEncoder(out, null)
    new GenericDatumWriter[Any](schema).write(encoder.encode(schema)(value), avro)
    avro.flush()
    out.toByteArray
  }

  /** The generic path: Avro's generic reader, then the decode function. */
  def generic[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): T = {
    val in = DecoderFactory.get().binaryDecoder(bytes, null)
    val value = new GenericDatumReader[Any](schema, schema, GenericData.get).read(null, in)
    require(in.isEnd, "the generic reader left bytes behind")
    decoder.decode(schema)(value)
  }

  /** The direct path. It must consume exactly the datum. */
  def direct[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): T = {
    val in = DecoderFactory.get().binaryDecoder(bytes, null)
    val value = DirectStreamReading.read(decoder.directReader(schema), in)
    require(in.isEnd, "the direct reader left bytes behind")
    value
  }

  /** Outcome of a decode: the value, or the exception class and message. */
  def outcome[T](f: => T): Either[(Class[_], String), T] =
    try Right(f) catch { case e: Exception => Left((e.getClass, e.getMessage)) }

  /** Arrays compare by reference, so compare their contents instead. */
  def normalize(value: Any): Any = value match {
    // NaN is not equal to itself.
    case d: Double if d.isNaN => "NaN"
    case f: Float if f.isNaN => "NaN"
    case array: Array[_] => (array.getClass, array.toList.map(normalize))
    // Maps keep their iteration order here, so the order is compared too.
    case map: Map[_, _] => (map.getClass, map.toList.map { case (k, v) => (k, normalize(v)) })
    // The runtime class is compared too, for example List against ArraySeq.
    case iterable: Iterable[_] => (iterable.getClass, iterable.toList.map(normalize))
    case product: Product if product.productArity > 0 => (product.getClass, product.productIterator.map(normalize).toList)
    case other => other
  }

  /** Writes the value, decodes it both ways and returns both results, normalized. */
  def both[T](value: T, schema: Schema, encoder: Encoder[T], decoder: Decoder[T], blockSize: Int = 0): (Any, Any) = {
    val bytes = write(encoder, schema, value, blockSize)
    (normalize(generic(decoder, schema, bytes)), normalize(direct(decoder, schema, bytes)))
  }

  /**
    * Runs `body` with these logical type conversions. A conversion applies to the whole JVM,
    * which all test suites share, so they are removed again.
    */
  def withConversions[A](conversions: Conversion[?]*)(body: => A): A = {
    conversions.foreach(GenericData.get.addLogicalTypeConversion)
    try body
    // `getConversions` is a live view of the registered conversions.
    finally conversions.foreach(GenericData.get.getConversions.remove(_))
  }

  /** An equal schema plus one property. It is not equal to the original, so streams take the generic path. */
  def genericOnly(schema: Schema): Schema = {
    val copy = new Schema.Parser().parse(schema.toString)
    copy.addProp("direct-decode-test", "generic")
    copy
  }

  def recordOf(schema: Schema, values: (String, Any)*): GenericData.Record = {
    val record = new GenericData.Record(schema)
    values.foreach((name, value) => record.put(name, value))
    record
  }

  /** Binary data of generic values, which no decoder needs to accept. */
  def binaryOf(schema: Schema, values: Any*): Array[Byte] = {
    val writer = new GenericDatumWriter[Any](schema)
    rawBytes(out => values.foreach(writer.write(_, out)))
  }

  /** Bytes written by hand. They need not be valid Avro data. */
  def rawBytes(write: AvroEncoder => Unit): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val avro = EncoderFactory.get().directBinaryEncoder(out, null)
    write(avro)
    avro.flush()
    out.toByteArray
  }

  /** The outcome of every next() until the end. It stops after `max` steps, in case the end never comes. */
  def outcomes[T](iterator: Iterator[T], max: Int = 10): List[Any] =
    Iterator.continually(iterator).takeWhile(_.hasNext).take(max).map(it => outcome(normalize(it.next()))).toList

  /** What a binary stream reads from these bytes: on the generic path, and on the direct path. */
  def bothStreams[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): (List[Any], List[Any]) = {
    def read(writerSchema: Schema) =
      outcomes(AvroInputStream.binary[T](using decoder).from(bytes).build(writerSchema, schema).iterator)
    (read(genericOnly(schema)), read(schema))
  }

  /** The outcome of one datum and the number of bytes left after it: on the generic path, and on the direct path. */
  def bothOutcomes[T](decoder: Decoder[T], schema: Schema, bytes: Array[Byte]): (Any, Any) = {
    def read(f: BinaryDecoder => Any) = {
      val in = DecoderFactory.get().binaryDecoder(bytes, null)
      (outcome(normalize(f(in))), in.remainingBytes())
    }
    val decode = decoder.decode(schema)
    val reader = decoder.directReader(schema)
    (read(in => decode(new GenericDatumReader[Any](schema, schema, GenericData.get).read(null, in))),
      read(in => DirectStreamReading.read(reader, in)))
  }
}
