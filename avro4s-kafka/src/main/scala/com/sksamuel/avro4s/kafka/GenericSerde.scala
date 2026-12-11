package com.sksamuel.avro4s.kafka

import java.io.ByteArrayOutputStream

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

  // Prepare each codec once per serde instance, not once per message. Preparation is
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

  override def serializer(): Serializer[T] = this

  override def deserializer(): Deserializer[T] = this

  override def deserialize(topic: String, data: Array[Byte]): T = {
    if (data == null) null else {

      val avroInputStream = avroFormat match {
        case AvroFormat.Binary => AvroInputStream.binary[T](using preparedDecoder)
        case AvroFormat.Json   => AvroInputStream.json[T](using preparedDecoder)
        case AvroFormat.Data   => AvroInputStream.data[T](using preparedDecoder)
      }

      val input = avroInputStream.from(data).build(schema, schema)
      val result = input.iterator.next()
      input.close()
      result
    }
  }

  override def close(): Unit = ()

  override def configure(configs: java.util.Map[String, _], isKey: Boolean): Unit = ()

  override def serialize(topic: String, data: T): Array[Byte] = {
    if (data == null) null else avroFormat match {
      // A new writer per message, because threads share the serde. It reuses the prepared
      // encoder and returns the bytes of a binary stream, without the stream's buffers.
      case AvroFormat.Binary => DirectStreamWriter.prepare(preparedEncoder, writerSchema).toBytes(data)
      case AvroFormat.Json   => writeStream(AvroOutputStream.json[T](writerSchema, preparedEncoder), data)
      case AvroFormat.Data   => writeStream(AvroOutputStream.data[T](writerSchema, preparedEncoder), data)
    }
  }

  private def writeStream(stream: AvroOutputStreamBuilder[T], data: T): Array[Byte] = {
    val baos = new ByteArrayOutputStream()
    val output = stream.to(baos).build()
    output.write(data)
    output.close()
    baos.toByteArray
  }
}
