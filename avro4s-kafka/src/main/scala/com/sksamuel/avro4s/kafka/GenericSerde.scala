package com.sksamuel.avro4s.kafka

import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import scala.util.Using

import com.sksamuel.avro4s.{AvroFormat, AvroInputStream, AvroOutputStream, AvroOutputStreamBuilder, AvroSchema, Decoder, DirectStreamWriter, Encoder, PreparedDecoder, PreparedEncoder, SchemaFor}
import org.apache.avro.Schema
import org.apache.kafka.common.serialization.{Deserializer, Serde, Serializer}

/**
  * Kafka Serde using Avro4s for serializing to/deserialising from case classes into Avro records, without integration
  * with the Confluent schema registry.
 *
 * The implicit schemaFor instance is used as the writer schema when deserializing, in case it needs to diverge
 * from both writer schema used in serialize, and the desired schema in deserialize.
 *
 * The schema is read from the SchemaFor instance once, when the serde is built. A SchemaFor
 * whose schema changes later does not change an existing serde.
 */
class GenericSerde[T >: Null : SchemaFor : Encoder : Decoder](avroFormat: AvroFormat = AvroFormat.Binary) extends Serde[T]
  with Deserializer[T]
  with Serializer[T]
  with Serializable {

  // Binary/JSON messages use the in-memory graph, without exporting its schema.
  // Data containers additionally require a losslessly serializable schema.
  // Messages are written with this schema, also when a subclass overrides `schema`.
  private val writerSchema: Schema = if (avroFormat == AvroFormat.Data) AvroSchema[T] else SchemaFor[T].schema

  // Messages are read with this schema.
  val schema: Schema = writerSchema

  // Reuse each prepared codec for successive messages. Preparation is
  // still lazy, on the first message. The key is the identity of the schema: every
  // message below is written with `writerSchema` and read with `schema`. The prepared
  // functions are transient inside these wrappers, so a deserialized serde (Kafka
  // Streams, Spark) prepares again on first use.
  // A subclass that overrides `schema` in its body sets it after this point. Its decoder
  // is then prepared for every message, as before. The result is the same.
  // Plain vals, not lazy vals: scalac nulls a field that only a lazy initializer
  // reads, once that initializer has run. The encoder and decoder would then be
  // missing from a serde that is serialized after first use.
  private val preparedEncoder: Encoder[T] = new PreparedEncoder(summon[Encoder[T]], writerSchema)
  private val preparedDecoder: Decoder[T] = new PreparedDecoder(summon[Decoder[T]], schema)

  // A custom codec can capture scratch state in the function it prepares. Give an
  // overlapping or reentrant call its own preparation without blocking either call.
  @transient private lazy val encoding = new AtomicBoolean()
  @transient private lazy val decoding = new AtomicBoolean()

  private inline def withCodec[C, A](busy: AtomicBoolean, cached: C, original: C)(inline use: C => A): A =
    if (busy.compareAndSet(false, true)) {
      try use(cached) finally busy.set(false)
    } else use(original)

  override def serializer(): Serializer[T] = this

  override def deserializer(): Deserializer[T] = this

  override def deserialize(topic: String, data: Array[Byte]): T = {
    if (data == null) null else withCodec(decoding, preparedDecoder, summon[Decoder[T]]) { decoder =>

      val avroInputStream = avroFormat match {
        case AvroFormat.Binary => AvroInputStream.binary[T](using decoder)
        case AvroFormat.Json   => AvroInputStream.json[T](using decoder)
        case AvroFormat.Data   => AvroInputStream.data[T](using decoder)
      }

      val input = avroInputStream.from(data).build(schema, schema)
      readStream(input)
    }
  }

  override def close(): Unit = ()

  override def configure(configs: java.util.Map[String, _], isKey: Boolean): Unit = ()

  override def serialize(topic: String, data: T): Array[Byte] = {
    if (data == null) null else withCodec(encoding, preparedEncoder, summon[Encoder[T]]) { encoder =>
      avroFormat match {
        case AvroFormat.Binary => DirectStreamWriter.prepare(encoder, writerSchema).toBytes(data)
        case AvroFormat.Json   => writeStream(AvroOutputStream.json[T](writerSchema, encoder), data)
        case AvroFormat.Data   => writeStream(AvroOutputStream.data[T](writerSchema, encoder), data)
      }
    }
  }

  private def writeStream(stream: AvroOutputStreamBuilder[T], data: T): Array[Byte] = {
    val baos = new ByteArrayOutputStream()
    val output = stream.to(baos).build()
    writeStream(output, data)
    baos.toByteArray
  }

  // Keep ownership here: successful reads/writes and user codec failures both
  // close the stream. Using retains secondary close failures as suppressed exceptions.
  private[kafka] def readStream(input: com.sksamuel.avro4s.AvroInputStream[T]): T =
    Using.resource(input)(_.iterator.next())

  private[kafka] def writeStream(output: com.sksamuel.avro4s.AvroOutputStream[T], data: T): Unit =
    Using.resource(output)(_.write(data))
}
