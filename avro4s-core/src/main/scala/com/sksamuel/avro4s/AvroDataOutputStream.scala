package com.sksamuel.avro4s

import java.io.OutputStream

import org.apache.avro.Schema
import org.apache.avro.file.{CodecFactory, DataFileWriter}
import org.apache.avro.generic.GenericDatumWriter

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

  val (writer, writeFn) = schema.getType match {
    case Schema.Type.BOOLEAN | Schema.Type.INT | Schema.Type.LONG | Schema.Type.FLOAT | Schema.Type.DOUBLE | Schema.Type.STRING =>
      val datumWriter = new GenericDatumWriter[T](schema)
      val dataFileWriter = new DataFileWriter[T](datumWriter)
      dataFileWriter.setCodec(codec)
      dataFileWriter.create(schema, out)
      // No encoding needed for these primitive types
      (dataFileWriter, (t: T) => dataFileWriter.append(t))
    case _ => // RECORD, ENUM, ARRAY, MAP, UNION, FIXED, BYTES, NULL
      // The datum writer copies the bytes of records that the direct path already wrote.
      val dataFileWriter = new DataFileWriter[Any](new ScratchDatumWriter(schema))
      dataFileWriter.setCodec(codec)
      dataFileWriter.create(schema, out)
      // Prepared after the header is written, as the generic path was. A preparation
      // error is the generic path's error, at the same call. See DirectStreamWriter.
      val direct = DirectStreamWriter.prepare(encoder, schema)
      (dataFileWriter, (t: T) => {
        // Encoding errors surface before append, unwrapped, as they did before.
        direct.writeDataFile(t, dataFileWriter)
      })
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
