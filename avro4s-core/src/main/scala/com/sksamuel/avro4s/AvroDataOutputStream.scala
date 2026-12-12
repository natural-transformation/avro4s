package com.sksamuel.avro4s

import java.io.OutputStream

import org.apache.avro.Schema
import org.apache.avro.file.{CodecFactory, DataFileWriter}

/**
  * An [[AvroOutputStream]] that writes the schema along with the messages.
  *
  * This is usually the format required when writing multiple messages to a single file.
  *
  * Some frameworks, such as a Kafka, store the Schema separately to messages, in which
  * case the [[AvroBinaryInputStream]] can be used.
  *
  * @param out      the underlying stream that data will be written to.
  * @param codec   compression codec
  * @param encoder the avro4s [[Encoder]] that will convert each value to a GenericRecord.
  */
case class AvroDataOutputStream[T](schema: Schema,
                                   out: OutputStream,
                                   codec: CodecFactory)
                                  (using encoder: Encoder[T]) extends AvroOutputStream[T] {

  // Validate the completed graph, including explicit/custom schemas, before the
  // container header serializes it. Binary-only streams retain their raw graph.
  avroutils.SchemaHelper.validateNames(schema)

  val (writer, writeFn) = {
    // Every schema uses its encoder, including scalar schemas whose Scala value
    // is not the Avro datum (for example UUID as STRING or Instant as LONG).
    val dataFileWriter = new DataFileWriter[Any](new ScratchDatumWriter(schema))
    dataFileWriter.setCodec(codec)
    dataFileWriter.create(schema, out)
    // Keep preparation after the header, as on the record path.
    val direct = DirectStreamWriter.prepare(encoder, schema)
    (dataFileWriter, (t: T) => direct.writeDataFile(t, dataFileWriter))
  }

  override def close(): Unit = {
    flush()
    writer.close()
  }

  override def write(t: T): Unit = {
    writeFn(t)
  }

  override def flush(): Unit = writer.flush()
  override def fSync(): Unit = writer.fSync()
}
