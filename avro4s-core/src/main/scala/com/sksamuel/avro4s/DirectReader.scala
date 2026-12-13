package com.sksamuel.avro4s

import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.avro.io.{Decoder => AvroDecoder}

/**
  * A [[DirectReader]] reads one value of type T straight from Avro binary data.
  *
  * The generic path first builds a tree of Avro objects (records, `Utf8`,
  * arrays, hash maps, boxed values) and then converts that tree into Scala values.
  * A direct reader skips the tree. It is prepared once for a schema by
  * [[Decoder.directReader]], like the function returned by [[Decoder.decode]],
  * and it is reused for many values.
  *
  * Contract for implementations:
  *  - The data was written with exactly the schema the reader was prepared for.
  *    The input streams only use direct readers when the writer schema equals the
  *    reader schema. Otherwise they keep the generic path, which resolves the schemas.
  *  - The schema can be any schema, also a union, or one of another type. [[Decoder.directReader]]
  *    returns `super.directReader(schema)` for each schema that its reader does not know.
  *  - `read` consumes its complete datum, also when a conversion fails. A conversion
  *    failure (for example a malformed UUID text) is thrown as a [[DirectDecodingFailure]]
  *    after the datum is consumed, whatever it is, also a LinkageError. Otherwise the stream
  *    is left in the middle of a record, and a field does not take its default.
  *  - Failures of the Avro decoder itself (end of input, corrupt data) are thrown as
  *    they are, like on the generic path. The input is then not at a datum boundary.
  *  - The result equals what `decode(schema)` returns for the generic value of the datum.
  *  - A reader is immutable and safe to share between threads. It is Java-serializable when
  *    the decode functions it holds are. Enum readers rebuild their cached symbols
  *    from the schema after deserialization.
  *
  * For example, the decoder of a `case class Code(text: String)`:
  * {{{
  * given Decoder[Code] = new Decoder[Code] {
  *   override def decode(schema: Schema): Any => Code = value => Code(value.toString)
  *
  *   override def directReader(schema: Schema): DirectReader[Code] =
  *     if (schema.getType != Schema.Type.STRING) super.directReader(schema)
  *     else in => Code(in.readString())
  * }
  * }}}
  */
trait DirectReader[T] extends Serializable {
  def read(in: AvroDecoder): T
}

/**
  * Wraps an exception thrown while converting a datum that is already consumed.
  * See [[DirectReader]].
  *
  * Containers (records, arrays, maps) catch it, finish reading their own datum, and
  * then rethrow it. The input streams unwrap it and throw the original cause, so
  * callers see the same exception as on the generic path. It has no stack trace of
  * its own: it is only a carrier, and the cause keeps its own stack trace.
  *
  * A custom [[DirectReader]] that converts after reading throws its conversion
  * failures wrapped in this class.
  */
final class DirectDecodingFailure(cause: Throwable) extends RuntimeException(null, cause, false, false)

private[avro4s] object DirectReader {

  /**
    * Runs a conversion of a datum that is already consumed.
    * Any failure becomes a [[DirectDecodingFailure]]; an existing one passes through.
    * Inlined, so it allocates nothing on the success path.
    */
  inline def guard[A](inline body: A): A =
    try body
    catch {
      case e: DirectDecodingFailure => throw e
      case e: Throwable => throw new DirectDecodingFailure(e)
    }

  /**
    * The default direct reader of a [[Decoder]]: read the generic Avro value of
    * this datum, exactly as Avro's generic reader would build it, then apply the
    * decoder's normal decode function. This is what custom user decoders get.
    * It calls `decode(schema)` once, as the generic path does when it prepares.
    * It is exact by construction, and it still avoids the generic tree of the
    * parents of this datum.
    */
  def fallback[T](decoder: Decoder[T], schema: Schema): DirectReader[T] = generic(decoder.decode(schema), schema)

  /** Reads the generic Avro value of this schema, and then applies a prepared decode function. */
  def generic[T](decode: Any => T, schema: Schema): DirectReader[T] = new FallbackReader[T](decode, schema)

  /**
    * True when Avro's generic reader converts this schema's logical type into
    * another object. Avro loads conversions with a ServiceLoader, so this depends
    * on the classpath. Direct readers fall back for such nodes.
    */
  def hasConversion(schema: Schema): Boolean = {
    val logicalType = schema.getLogicalType
    logicalType != null && GenericData.get.getConversionFor(logicalType) != null
  }

  /** True when the schema is of this type and has no logical type conversion. */
  def isPlain(schema: Schema, tpe: Schema.Type): Boolean =
    schema.getType == tpe && !hasConversion(schema)

  /** Builds a reader from a function. Scala lambdas are serializable. */
  def of[T](f: AvroDecoder => T): DirectReader[T] = new FunctionReader[T](f)

  /**
    * Reads with `reader` and then applies `f` to the result. Used by [[Decoder.map]].
    * The datum is consumed before `f` runs, so a failure of `f` is deferred safely.
    */
  def mapped[T, U](reader: DirectReader[T], f: T => U): DirectReader[U] = new MappedReader(reader, f)
}

private final class FunctionReader[T](f: AvroDecoder => T) extends DirectReader[T] {
  override def read(in: AvroDecoder): T = f(in)
}

private final class MappedReader[T, U](reader: DirectReader[T], f: T => U) extends DirectReader[U] {
  override def read(in: AvroDecoder): U = {
    val value = reader.read(in)
    DirectReader.guard(f(value))
  }
}

private final class FallbackReader[T](decode: Any => T, schema: Schema) extends DirectReader[T] {
  private val generic = new GenericValueReader(schema)

  override def read(in: AvroDecoder): T = {
    val value = generic.read(in)
    DirectReader.guard(decode(value))
  }
}
