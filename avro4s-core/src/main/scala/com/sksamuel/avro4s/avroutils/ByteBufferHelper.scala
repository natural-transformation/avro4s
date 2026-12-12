package com.sksamuel.avro4s.avroutils

import java.nio.ByteBuffer

private[avro4s] object ByteBufferHelper {
  /** The remaining bytes, without changing the buffer's position, limit or mark. */
  def asArray(byteBuffer: ByteBuffer): Array[Byte] = {
    // Preserve the existing shared-array contract when the entire backing array
    // is visible. Views need their own array so bytes outside the view cannot leak.
    if (byteBuffer.hasArray && byteBuffer.arrayOffset() == 0 &&
        byteBuffer.position() == 0 && byteBuffer.remaining() == byteBuffer.array().length)
      byteBuffer.array()
    else {
      val bytes = new Array[Byte](byteBuffer.remaining())
      byteBuffer.get(byteBuffer.position(), bytes)
      bytes
    }
  }
}
