package com.sksamuel.avro4s

import org.apache.avro.{AvroTypeException, Schema, SystemLimitException}
import org.apache.avro.generic.{GenericData, GenericFixed}
import org.apache.avro.io.{DatumReader, Decoder => AvroDecoder}

import java.io.EOFException

/**
  * Reads one datum as the generic Avro value that Avro's generic reader builds
  * when the writer schema equals the reader schema.
  *
  * Avro 1.12 enables its "fast reader" by default. For such schemas it returns:
  * boxed primitives, a fresh `Utf8` for strings (or a `String` when the schema has
  * `avro.java.string = String`), a fresh `ByteBuffer` for bytes, a fresh
  * `GenericData.Fixed`, and one shared `EnumSymbol` per enum symbol.
  * Most leaves are read by hand here to avoid the generic reader's set-up.
  * Records, arrays, maps, unions, enums and logical types with a registered conversion
  * use Avro's own fast reader, so they are exact by construction.
  *
  * Avro's `GenericDatumReader.read` also opens an allocation scope around each datum.
  * This class does not: the streams open one around the whole top-level datum.
  */
private[avro4s] final class GenericValueReader(schema: Schema) extends Serializable {

  // Reads a leaf by hand, or null for every other schema. It is chosen once, here: testing
  // the schema type for every value costs more than reading most values.
  private val leaf: AvroDecoder => Any =
    if (DirectReader.hasConversion(schema)) null else GenericValueReader.leaf(schema)

  // Avro's fast reader, as `GenericDatumReader.read` would build it on its first call. That
  // class keeps it in a plain field, which is not safe here: the direct reader of a serde is
  // shared between threads. A lazy val publishes it safely.
  // It is not serializable, so it is rebuilt after deserialization.
  @transient private lazy val fastReader: DatumReader[Any] =
    GenericData.get.getFastReaderBuilder.createDatumReader[Any](schema, schema)

  def read(in: AvroDecoder): Any = if (leaf != null) leaf(in) else fastReader.read(null, in)
}

private[avro4s] object GenericValueReader {

  /**
    * A function that reads a leaf as Avro's fast reader does, or null for the other schemas.
    * Scala lambdas are serializable.
    */
  private def leaf(schema: Schema): AvroDecoder => Any = schema.getType match {
    case Schema.Type.NULL => in => { in.readNull(); null }
    case Schema.Type.BOOLEAN => _.readBoolean()
    case Schema.Type.INT => _.readInt()
    case Schema.Type.LONG => _.readLong()
    case Schema.Type.FLOAT => _.readFloat()
    case Schema.Type.DOUBLE => _.readDouble()
    case Schema.Type.STRING =>
      val javaStrings = GenericData.StringType.String.name == schema.getProp(GenericData.STRING_PROP)
      if (javaStrings) _.readString() else _.readString(null)
    case Schema.Type.BYTES => _.readBytes(null)
    case Schema.Type.FIXED => in =>
      val fixed = GenericData.get.createFixed(null, schema).asInstanceOf[GenericFixed]
      in.readFixed(fixed.bytes(), 0, schema.getFixedSize)
      fixed
    case _ => null
  }

  /**
    * One symbol object per symbol of an ENUM schema, as Avro's fast reader shares them.
    * Mirrors `FastReaderBuilder.createEnumReader` (Avro 1.12.2), which creates them with
    * `GenericData.createEnum` for the reader schema.
    */
  def enumSymbols(schema: Schema): Array[AnyRef] = {
    val symbols = schema.getEnumSymbols
    Array.tabulate(symbols.size)(i => GenericData.get.createEnum(symbols.get(i), schema))
  }

  /** Reads an enum index with the same range check and message as Avro's fast reader (`FastReaderBuilder.createEnumReader`, Avro 1.12.2). */
  def enumIndex(in: AvroDecoder, size: Int): Int = {
    val index = in.readEnum()
    if (index < 0 || index >= size)
      throw new AvroTypeException(s"Enumeration out of range: must be in [0, $size), but received $index")
    index
  }

  /**
    * Reads a BYTES datum into a fresh array, with the same limit and end-of-input checks
    * (and messages) as `BinaryDecoder.readBytes` (Avro 1.12.2), but without its ByteBuffer.
    */
  def readByteArray(in: AvroDecoder): Array[Byte] = {
    val length = SystemLimitException.checkMaxBytesLength(in.readLong())
    if (length > 0) {
      val remaining = in.remainingBytes()
      if (remaining >= 0 && length > remaining)
        throw new EOFException(s"Attempted to read $length bytes, but only $remaining bytes are available")
    }
    val bytes = new Array[Byte](length)
    in.readFixed(bytes, 0, length)
    bytes
  }

  /** Reads a union branch index with the same range check and message as Avro's fast reader (`FastReaderBuilder.createUnionReader`, Avro 1.12.2). */
  def unionIndex(in: AvroDecoder, size: Int): Int = {
    val index = in.readIndex()
    if (index < 0 || index >= size)
      throw new AvroTypeException(s"Union branch index out of range: must be in [0, $size), but received $index")
    index
  }
}
