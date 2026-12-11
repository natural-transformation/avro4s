package com.sksamuel.avro4s

import org.apache.avro.Schema

import java.io.OutputStream
import org.apache.avro.generic.GenericDatumWriter

class AvroBinaryOutputStream[T](schema: Schema,
                                os: OutputStream,
                                serializer: org.apache.avro.io.Encoder)
                               (using encoder: Encoder[T]) extends AvroOutputStream[T] {

  // Plain binary serializers take the direct path: values are written straight to
  // them, without building generic records. Every other serializer keeps the generic
  // path: JSON, and the blocking binary encoders. See DirectStreamWriter.isPlainBinary.
  private val direct: DirectStreamWriter[T] | Null =
    if (DirectStreamWriter.isPlainBinary(serializer)) DirectStreamWriter.prepare(encoder, schema) else null

  private val datumWriter = if (direct == null) new GenericDatumWriter[Any](schema) else null
  private val encodeT = if (direct == null) encoder.encode(schema) else null

  override def close(): Unit = {
    flush()
    os.close()
  }

  override def write(t: T): Unit = {
    val directWriter = direct
    if (directWriter != null) directWriter.writeBinary(t, serializer)
    else {
      val datum = encodeT(t)
      datumWriter.write(datum, serializer)
    }
  }

  override def flush(): Unit = serializer.flush()
  override def fSync(): Unit = ()
}
