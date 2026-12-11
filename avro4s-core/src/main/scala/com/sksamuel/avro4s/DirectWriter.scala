package com.sksamuel.avro4s

import org.apache.avro.Schema
import org.apache.avro.generic.{GenericData, GenericDatumWriter}
import org.apache.avro.io.{Encoder => AvroEncoder}

/**
  * A [[DirectWriter]] writes a Scala value straight to a binary encoder of Avro.
  *
  * The normal path builds a generic value first (an [[ImmutableRecord]] tree with
  * boxed numbers, `Utf8` strings and Java collections) and then lets Avro's
  * `GenericDatumWriter` turn that tree into bytes. The tree is garbage as soon as the
  * bytes are written. A direct writer skips the tree. Binary and data output streams
  * use direct writers. JSON output keeps the generic path.
  *
  * [[Encoder.directWriter]] returns one. The default implementation takes the generic
  * path for that value, so a custom [[Encoder]] keeps working without one. A custom
  * encoder that implements its own direct writer must meet this contract:
  *
  *  - '''Same bytes.''' For every value, `write` writes exactly the bytes that
  *    `GenericDatumWriter` writes for the value `encoder.encode(schema)` returns, for the
  *    schema the writer was prepared with.
  *  - '''Any schema.''' The schema can be any schema, also a union, or one of another type.
  *    `Encoder.directWriter(schema)` returns `super.directWriter(schema)` for each schema that
  *    its writer does not know. Avro's generic writer checks that a value fits its schema. A
  *    direct writer has to do that itself. Otherwise it writes damaged data, without an error.
  *  - '''Same preparation.''' `Encoder.directWriter(schema)` checks the schema like
  *    `encode(schema)` does and throws the same exception when `encode(schema)` would
  *    throw. It prepares nested encoders in the same order as `encode(schema)`.
  *  - '''Thread-safe.''' A prepared writer can be shared by many threads. It must hold no
  *    unsynchronised mutable state.
  *  - '''Serializable when its encode functions are.''' A writer survives Java
  *    serialization when the functions that `encode(schema)` returns, for it and for the
  *    writers inside it, do. Most built-in writers do. The writers of a BYTES or FIXED
  *    decimal do not, because their functions hold Avro's decimal logical type.
  *  - '''Complete or nothing.''' When a value cannot be written, `write` throws. The
  *    stream then discards everything written for that record, so a writer does not
  *    need to undo partial output, but it must have no other lasting side effect.
  *  - '''Stable arrays.''' A byte array that `write` passes to another direct writer keeps
  *    its content until the record is complete. An array that `write` passes to `out`
  *    itself may change right away.
  *  - '''Unions.''' `writeInUnion` writes the branch index the generic writer would pick
  *    (`GenericData.resolveUnion` of the generic value), then the value. It returns false,
  *    having written nothing, when it cannot know that branch. The caller then takes the
  *    generic path for the whole union value. The default always returns false, which is
  *    correct but slow. See [[DirectWriter.writeInUnion]] for what it costs.
  *
  * For example, the encoder of a `case class Code(text: String)`:
  * {{{
  * given Encoder[Code] = new Encoder[Code] {
  *   override def encode(schema: Schema): Code => AnyRef = code => code.text
  *
  *   override def directWriter(schema: Schema): DirectWriter[Code] =
  *     if (schema.getType != Schema.Type.STRING) super.directWriter(schema)
  *     else new DirectWriter[Code] {
  *       override def write(code: Code, out: AvroEncoder): Unit = out.writeString(code.text)
  *
  *       override def writeInUnion(code: Code, union: Schema, out: AvroEncoder): Boolean =
  *         val index = union.getIndexNamed("string")
  *         if (index != null) { out.writeIndex(index); write(code, out) }
  *         index != null
  *     }
  * }
  * }}}
  */
trait DirectWriter[T] extends Serializable {

  /** Writes one value, following the schema this writer was prepared with. */
  def write(value: T, out: AvroEncoder): Unit

  /**
    * Writes the value as one branch of `union`: first the branch index that
    * `GenericData.resolveUnion` picks for the generic value, then the value itself.
    *
    * The generic writer picks the branch by the name of the generic value's type
    * ("string", "long", a record's full name, ...). Returns false, having written
    * nothing, when this writer cannot know that name without building the generic
    * value, or when the union has no branch with that name. The caller then falls back
    * to the generic path, which raises its own error when there is no branch.
    *
    * The default returns false for every value. That is always correct, but then every
    * value inside an Option, an Either or a union takes the generic path:
    *
    *  - it builds the generic value, so nothing is saved for it;
    *  - the generic path is prepared, with `encode(schema)`, at the first such value and not
    *    when the stream is built, so a preparation error can surface there;
    *  - a function given to `contramap` runs twice per value: once for the attempt and once
    *    on the generic path. A function with side effects can notice that.
    *
    * So a custom writer that knows the name of its branch should override this method.
    */
  def writeInUnion(value: T, union: Schema, out: AvroEncoder): Boolean = false
}

private[avro4s] object DirectWriter {

  /**
    * Prepares the writer a binary or data stream uses for its root schema.
    *
    * Logical-type conversions registered on `GenericData.get()` (for example through a
    * `ServiceLoader`) change what the generic writer writes. Direct writers do not
    * apply them, so in that case the whole value takes the generic path. The check runs
    * once, when the stream is built. A conversion registered later is not seen by
    * streams that already exist.
    */
  def forStream[T](encoder: Encoder[T], schema: Schema): DirectWriter[T] =
    if (GenericData.get().getConversions.isEmpty) encoder.directWriter(schema)
    else new GenericFallbackWriter(encoder, schema)

  /**
    * `direct` when `encoder` is exactly the built-in class `builtIn`, else its generic path.
    *
    * Some built-in encoder classes are public and open. A user's subclass may override
    * `encode`, and the direct writer of the built-in class would ignore that. So only the
    * class itself gets its direct writer. A subclass keeps the path that calls its `encode`.
    */
  inline def onlyFor[T](encoder: Encoder[T], builtIn: Class[?], schema: Schema)(inline direct: DirectWriter[T]): DirectWriter[T] =
    if (encoder.getClass eq builtIn) direct else new GenericFallbackWriter(encoder, schema)

  /**
    * Writes the union index of the branch called `name`, then lets `writeValue` write
    * the value. Returns false, having written nothing, when the union has no such branch.
    */
  inline def writeBranch(name: String, union: Schema, out: AvroEncoder)(inline writeValue: Unit): Boolean = {
    // Schema.getIndexNamed is a HashMap lookup that returns a cached Integer.
    val index = union.getIndexNamed(name)
    if (index == null) false
    else {
      out.writeIndex(index.intValue)
      writeValue
      true
    }
  }
}

/**
  * A [[DirectWriter]] whose generic value always has the same type name.
  *
  * @param branchName the name `GenericData` gives the generic value in a union.
  */
private[avro4s] abstract class NamedDirectWriter[T](branchName: String) extends DirectWriter[T] {
  override def writeInUnion(value: T, union: Schema, out: AvroEncoder): Boolean =
    DirectWriter.writeBranch(branchName, union, out)(write(value, out))
}

/**
  * The generic path for one node: build the generic value with `encoder.encode(schema)`,
  * then write it with a `GenericDatumWriter`.
  *
  * Custom user encoders and schema combinations without a proven direct writer use it.
  * The encode function is prepared eagerly, so preparation errors surface when the
  * writer is prepared, as on the generic path, and `encode(schema)` runs exactly once.
  *
  * Other writers keep one as a lazy fallback for rare values. They all build it in a
  * method of their own, not in the lazy val: `lazy val fallback = newFallback`. Scala sets
  * a constructor field to null once the only lazy val that reads it is initialised. The
  * lazy val is transient, so a writer that is serialized after it used its fallback must
  * be able to build it again. A method that reads the fields keeps them.
  */
private[avro4s] final class GenericFallbackWriter[T](encoder: Encoder[T], schema: Schema) extends DirectWriter[T] {

  private val encodeT: T => AnyRef = encoder.encode(schema)

  // GenericDatumWriter is not Serializable. It is cheap to rebuild after deserialization.
  // It keeps no state between calls, so one instance can be shared between threads.
  @transient private lazy val datumWriter = new GenericDatumWriter[Any](schema)

  // The writer for the union this node was last written into, with that union.
  // One immutable pair, replaced as a whole, so a racing thread sees either the old
  // or the new pair. A node normally sits in one union, so this is set once.
  @transient @volatile private var lastUnion: GenericFallbackWriter.UnionWriter = null

  override def write(value: T, out: AvroEncoder): Unit = {
    // Encoder phase: an error here leaves nothing written, as on the generic path.
    val datum = encodeT(value)
    writeGeneric(datumWriter, datum, out)
  }

  /**
    * Writes the generic value as a branch of `union`, exactly as the generic writer
    * writes a union: `resolveUnion` picks the branch, then the index and the value are
    * written. A value no branch accepts fails with Avro's `UnresolvedUnionException`.
    * It never returns false, so the caller never prepares its own generic path again.
    */
  override def writeInUnion(value: T, union: Schema, out: AvroEncoder): Boolean = {
    val datum = encodeT(value)
    writeGeneric(unionWriter(union), datum, out)
    true
  }

  private def unionWriter(union: Schema): GenericDatumWriter[Any] = {
    val cached = lastUnion
    if (cached != null && (cached.union eq union)) cached.writer
    else {
      val created = new GenericFallbackWriter.UnionWriter(union, new GenericDatumWriter[Any](union))
      lastUnion = created
      created.writer
    }
  }

  private def writeGeneric(writer: GenericDatumWriter[Any], datum: AnyRef, out: AvroEncoder): Unit = {
    // Writer phase: on the generic path an error here happens after earlier bytes of the
    // record were written. The scratch encoder of a stream records that the error came from Avro's
    // writer, so the stream can reproduce that state. See DirectStreamWriter.
    ScratchEncoder.startGenericWrite(out, datum)
    writer.write(datum, out)
    ScratchEncoder.endGenericWrite(out)
  }
}

private[avro4s] object GenericFallbackWriter {
  final class UnionWriter(val union: Schema, val writer: GenericDatumWriter[Any])
}

/** Applies `f` and writes the result with `inner`. The direct twin of `Encoder.contramap`. */
private[avro4s] final class ContramapDirectWriter[T, U](inner: DirectWriter[T], f: U => T) extends DirectWriter[U] {
  override def write(value: U, out: AvroEncoder): Unit = inner.write(f(value), out)

  // When this returns false the caller falls back to the generic path, which applies f
  // again. That happens for values the inner writer cannot place in the union, and for
  // every value when it keeps the default writeInUnion. See DirectWriter.writeInUnion.
  override def writeInUnion(value: U, union: Schema, out: AvroEncoder): Boolean =
    inner.writeInUnion(f(value), union, out)
}
