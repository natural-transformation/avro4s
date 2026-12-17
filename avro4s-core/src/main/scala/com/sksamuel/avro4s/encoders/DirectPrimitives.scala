package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder, GenericFallbackWriter, NamedDirectWriter}
import org.apache.avro.Schema
import org.apache.avro.io.{Encoder => AvroEncoder}
import org.apache.avro.util.Utf8

/**
  * Writes a boxed number exactly as the generic path does: first `box`, the function of
  * the generic path, then Avro's `((Number) datum).intValue()` for INT, `longValue()` for
  * LONG, and so on.
  *
  * Values reach this writer already boxed (Magnolia's `deref` and erased generics box
  * them), and `box` returns a box of the right class unchanged, so nothing is allocated.
  * It also keeps the results for the other values that erasure lets through: a null
  * writes zero, and a box of another class fails with a ClassCastException. Logical types
  * change nothing on the generic path without registered conversions, so they are ignored
  * here too.
  *
  * @param branchType the type of the union branch for the box, or null for none.
  * @param schemaType the type of the schema this writer was prepared with.
  */
private[avro4s] final class NumberDirectWriter[T](box: Any => AnyRef, branchType: Schema.Type, schemaType: Schema.Type)
  extends DirectWriter[T] {

  override def write(value: T, out: AvroEncoder): Unit = writeAs(schemaType, value, out)

  // A union branch is found by the name of the box's type, and a branch called "long"
  // always has type LONG. The prepared type can belong to another branch: an Either
  // prepares its Left with the first branch, so an Either[Int, Long] with the union
  // [long, int] prepares the Int with LONG. So the value follows the branch here.
  override def writeInUnion(value: T, union: Schema, out: AvroEncoder): Boolean =
    branchType != null && DirectWriter.writeBranch(branchType.getName, union, out)(writeAs(branchType, value, out))

  private def writeAs(numberType: Schema.Type, value: T, out: AvroEncoder): Unit = {
    val number = box(value).asInstanceOf[java.lang.Number]
    numberType match {
      case Schema.Type.INT => out.writeInt(number.intValue)
      case Schema.Type.LONG => out.writeLong(number.longValue)
      case Schema.Type.FLOAT => out.writeFloat(number.floatValue)
      case _ => out.writeDouble(number.doubleValue)
    }
  }
}

private[avro4s] object NumberDirectWriter {

  def isNumeric(schema: Schema): Boolean = schema.getType match {
    case Schema.Type.INT | Schema.Type.LONG | Schema.Type.FLOAT | Schema.Type.DOUBLE => true
    case _ => false
  }

  /**
    * The writer for an encoder whose generic value is a boxed `java.lang.Number`.
    *
    * The generic writer converts through `Number` by the schema's type: an `Int`
    * written with a LONG schema becomes a long, a `Long` with an INT schema is
    * truncated by `intValue`. Other schema types fail in the generic writer, so they
    * keep the generic path and its error.
    */
  def forSchema[T](encoder: Encoder[T], box: Any => AnyRef, branchType: Schema.Type, schema: Schema): DirectWriter[T] =
    if (isNumeric(schema)) new NumberDirectWriter[T](box, branchType, schema.getType)
    else new GenericFallbackWriter(encoder, schema)
}

/**
  * Writes a boxed boolean, as `GenericDatumWriter` does with `(Boolean) datum`. The box
  * function of the generic path comes first, as in [[NumberDirectWriter]]: null writes false.
  */
private[avro4s] object BooleanDirectWriter extends NamedDirectWriter[Any]("boolean") {
  override def write(value: Any, out: AvroEncoder): Unit =
    out.writeBoolean(PrimitiveBoxes.BooleanBox(value).asInstanceOf[java.lang.Boolean].booleanValue)

  def forSchema(encoder: Encoder[Boolean], schema: Schema): DirectWriter[Boolean] =
    if (schema.getType == Schema.Type.BOOLEAN) this.asInstanceOf[DirectWriter[Boolean]]
    else new GenericFallbackWriter(encoder, schema)
}

/**
  * Writes a long computed from a value, converted by the schema's type as the generic
  * writer converts a `java.lang.Long` through `Number`. The long is never boxed.
  */
private[avro4s] abstract class LongValueDirectWriter[T](schemaType: Schema.Type) extends DirectWriter[T] {

  /** The long the generic path would box. */
  def toLong(value: T): Long

  // In a union the value goes to the branch called "long", whatever type was prepared.
  // See NumberDirectWriter.
  override def writeInUnion(value: T, union: Schema, out: AvroEncoder): Boolean =
    DirectWriter.writeBranch("long", union, out)(out.writeLong(toLong(value)))

  override def write(value: T, out: AvroEncoder): Unit = {
    val l = toLong(value)
    schemaType match {
      case Schema.Type.LONG => out.writeLong(l)
      case Schema.Type.INT => out.writeInt(l.toInt)
      case Schema.Type.FLOAT => out.writeFloat(l.toFloat)
      case _ => out.writeDouble(l.toDouble)
    }
  }
}

/**
  * Writes an int computed from a value, converted by the schema's type as the generic
  * writer converts a `java.lang.Integer` through `Number`. The int is never boxed.
  */
private[avro4s] final class IntValueDirectWriter[T](schemaType: Schema.Type, toInt: T => Int)
  extends DirectWriter[T] {

  // In a union the value goes to the branch called "int", whatever type was prepared.
  // See NumberDirectWriter.
  override def writeInUnion(value: T, union: Schema, out: AvroEncoder): Boolean =
    DirectWriter.writeBranch("int", union, out)(out.writeInt(toInt(value)))

  override def write(value: T, out: AvroEncoder): Unit = {
    val i = toInt(value)
    schemaType match {
      case Schema.Type.INT => out.writeInt(i)
      case Schema.Type.LONG => out.writeLong(i.toLong)
      case Schema.Type.FLOAT => out.writeFloat(i.toFloat)
      case _ => out.writeDouble(i.toDouble)
    }
  }
}

/**
  * The encoder of a value that the generic path turns into one boxed `java.lang.Integer`,
  * such as the epoch day of a `LocalDate`. The direct writer writes the int unboxed.
  */
private[avro4s] final class IntValueEncoder[T](toInt: T => Int) extends Encoder[T] {
  override private[avro4s] def unionEncoding: Encoder.UnionType = Encoder.UnionType.Int

  override def encode(schema: Schema): T => AnyRef = value => java.lang.Integer.valueOf(toInt(value))

  override def directWriter(schema: Schema): DirectWriter[T] =
    if (NumberDirectWriter.isNumeric(schema)) new IntValueDirectWriter[T](schema.getType, toInt)
    else new GenericFallbackWriter(this, schema)
}

/**
  * The identity encoder of [[Utf8]] values. Before it was an anonymous
  * `Encoder.identity`; a named object can also give its direct writer.
  */
private[avro4s] object Utf8IdentityEncoder extends Encoder[Utf8] {
  private val identityFunction: Utf8 => AnyRef = utf8 => utf8

  override def encode(schema: Schema): Utf8 => AnyRef = identityFunction

  override def directWriter(schema: Schema): DirectWriter[Utf8] =
    if (schema.getType == Schema.Type.STRING) new Utf8DirectWriter(this, schema)
    else new GenericFallbackWriter(this, schema)
}

/**
  * Writes a [[Utf8]] that the identity encoder passes through. A null Utf8 fails inside
  * Avro's generic writer, so it keeps the generic path and its error.
  */
private[avro4s] final class Utf8DirectWriter(encoder: Encoder[Utf8], schema: Schema) extends NamedDirectWriter[Utf8]("string") {
  // Built on first use only: a null value is rare. Its encode function is the identity,
  // so building it later prepares no user code. Built by a method, see GenericFallbackWriter.
  @transient private lazy val fallback = newFallback
  private def newFallback = new GenericFallbackWriter(encoder, schema)

  // The generic path writes a null as the union's null branch, or fails without one.
  override def writeInUnion(value: Utf8, union: Schema, out: AvroEncoder): Boolean =
    value != null && super.writeInUnion(value, union, out)

  override def write(value: Utf8, out: AvroEncoder): Unit =
    if (value == null) fallback.write(value, out)
    else out.writeString(value)
}
