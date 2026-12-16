package com.sksamuel.avro4s

import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.specific.SpecificData

import java.nio.ByteBuffer
import org.apache.avro.generic.{GenericContainer, GenericFixed}
import org.apache.avro.util.Utf8

import java.util.UUID

trait TypeGuardedDecoding[T] extends Serializable {
  def guard(schema: Schema): PartialFunction[Any, Boolean]

  // Only a built-in guard whose representation matches the prepared branch
  // can be bypassed for an Avro datum. A user guard always controls dispatch.
  private[avro4s] def acceptsAvroBranch(schema: Schema, peer: TypeGuardedDecoding[?]): Boolean = false

  // A built-in conversion may yield to a more specific matching branch.
  // Custom guards retain their normal left-to-right precedence.
  private[avro4s] def yieldsTo(value: Any, own: Schema, other: Schema): Boolean = false
}

object TypeGuardedDecoding {
  import Schema.Type.*

  def apply[T](using g: TypeGuardedDecoding[T]): TypeGuardedDecoding[T] = g

  private[avro4s] abstract class Native[T](types: Schema.Type*) extends TypeGuardedDecoding[T] {
    // At this point both codecs are bound to their branches. A reader can
    // widen a plain number, but a logical value such as a date is not one.
    override private[avro4s] def acceptsAvroBranch(schema: Schema, peer: TypeGuardedDecoding[?]): Boolean = {
      val tpe = schema.getType
      peer.isInstanceOf[Native[?]] && tpe != UNION && tpe != NULL &&
        (types.isEmpty || types.head == tpe || (types.contains(tpe) && (tpe match {
          case INT | LONG | FLOAT => schema.getProp("logicalType") == null
          case _ => true
        })))
    }
  }

  given TypeGuardedDecoding[String] = new Native[String](STRING, BYTES, FIXED) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = text(schema)

  given TypeGuardedDecoding[Boolean] = new Native[Boolean](BOOLEAN) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Boolean => true
    }

  given TypeGuardedDecoding[Double] = new Native[Double](DOUBLE, FLOAT, LONG, INT) :
    override private[avro4s] def yieldsTo(value: Any, own: Schema, other: Schema): Boolean =
      value.isInstanceOf[Float | Long | Int]
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Double => true
      case _: Float if schema.getType == FLOAT && schema.getProp("logicalType") == null => true
      case _: Long if schema.getType == LONG && schema.getProp("logicalType") == null => true
      case _: Int if schema.getType == INT && schema.getProp("logicalType") == null => true
    }

  given TypeGuardedDecoding[Float] = new Native[Float](FLOAT, LONG, INT) :
    override private[avro4s] def yieldsTo(value: Any, own: Schema, other: Schema): Boolean =
      value.isInstanceOf[Long | Int]
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Float => true
      case _: Long if schema.getType == LONG && schema.getProp("logicalType") == null => true
      case _: Int if schema.getType == INT && schema.getProp("logicalType") == null => true
    }

  given TypeGuardedDecoding[Long] = new LongGuard

  // Identify built-ins by type so the same rules apply to deserialized codecs.
  private[avro4s] final class LongGuard extends Native[Long](LONG, INT) :
    override private[avro4s] def yieldsTo(value: Any, own: Schema, other: Schema): Boolean =
      value.isInstanceOf[Int | Short | Byte]
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Long => true
      case v: Int => true
      case v: Short => true
      case v: Byte => true
    }

  given TypeGuardedDecoding[Int] = new Native[Int](INT) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Int => true
    }

  given TypeGuardedDecoding[Short] = new Native[Short](INT) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case _: Short => true
      case _: Int if schema.getType == Schema.Type.INT => true
    }

  given TypeGuardedDecoding[Byte] = new Native[Byte](INT) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case _: Byte => true
      case _: Int if schema.getType == Schema.Type.INT => true
    }

  given TypeGuardedDecoding[UUID] = new Native[UUID](STRING, BYTES, FIXED) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = text(schema)

  given[T]: TypeGuardedDecoding[Map[String, T]] = new Native[Map[String, T]](MAP) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: java.util.Map[_, _] => true
    }

  given TypeGuardedDecoding[Array[Byte]] = new Native[Array[Byte]](BYTES, FIXED) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = binary(schema)

  given TypeGuardedDecoding[ByteBuffer] = new Native[ByteBuffer](BYTES, FIXED) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = binary(schema)

  // Both string and UUID readers accept UTF-8 stored as bytes or fixed.
  // Only the branch declared as a string should claim an Avro text datum.
  private def text(schema: Schema): PartialFunction[Any, Boolean] =
    if (schema.getType == Schema.Type.BYTES || schema.getType == Schema.Type.FIXED)
      binary(schema)
    else {
      case _: (Utf8 | String) => true
    }

  private def binary(schema: Schema): PartialFunction[Any, Boolean] = {
    case _: (ByteBuffer | Array[Byte]) if schema.getType == Schema.Type.BYTES => true
    case fixed: GenericFixed if matchesName(schema, fixed.getSchema.getFullName) => true
  }

  // Raw byte arrays can also be decoded element-wise. Keep that fallback
  // when there is no matching bytes branch.
  private abstract class ArrayGuard[T](types: Schema.Type*) extends Native[T](types*) {
    override private[avro4s] def yieldsTo(value: Any, own: Schema, other: Schema): Boolean =
      own.getType == Schema.Type.ARRAY && other.getType == Schema.Type.BYTES && value.isInstanceOf[Array[Byte]]
  }

  given[T]: TypeGuardedDecoding[List[T]] = new ArrayGuard[List[T]](ARRAY, BYTES, FIXED) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = collection(schema)

  given[T]: TypeGuardedDecoding[Seq[T]] = new ArrayGuard[Seq[T]](ARRAY, BYTES, FIXED) :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = collection(schema)

  private def collection(schema: Schema): PartialFunction[Any, Boolean] =
    if (schema.getType == Schema.Type.BYTES || schema.getType == Schema.Type.FIXED)
      binary(schema)
    else {
      case v: Array[_] => true
      case v: java.util.Collection[_] => true
      case v: Iterable[_] => true
    }

  given[T]: TypeGuardedDecoding[T] = new ArrayGuard[T]() :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: GenericContainer if matchesName(schema, v.getSchema.getFullName) => true
      // Older Avro-generated Java enums expose SCHEMA$ without GenericContainer.
      // Match the declared enum schema, never an overlapping symbol or ordinal.
      case v: java.lang.Enum[?] if !v.isInstanceOf[GenericContainer] && matchesJavaEnum(schema, v) => true
      // Logical types arrive as their Avro representation. The selected
      // decoder converts the value, including its logical unit or scale.
      case _: Int if schema.getType == Schema.Type.INT => true
      case _: Long if schema.getType == Schema.Type.LONG => true
      case _: Float if schema.getType == Schema.Type.FLOAT => true
      case _: Double if schema.getType == Schema.Type.DOUBLE => true
      case _: Boolean if schema.getType == Schema.Type.BOOLEAN => true
      case _: CharSequence if schema.getType == Schema.Type.STRING => true
      case _: (ByteBuffer | Array[Byte]) if schema.getType == Schema.Type.BYTES => true
      case _: (java.util.Collection[?] | Iterable[?] | Array[?]) if schema.getType == Schema.Type.ARRAY => true
      case _: java.util.Map[?, ?] if schema.getType == Schema.Type.MAP => true
    }

  private def matchesName(schema: Schema, fullName: String): Boolean =
    if (schema.isUnion) schema.getIndexNamed(fullName) != null
    else schema.getFullName == fullName

  private def matchesJavaEnum(schema: Schema, value: java.lang.Enum[?]): Boolean =
    try {
      val actual = SpecificData.get().getSchema(value.getDeclaringClass)
      actual.getType == Schema.Type.ENUM && matchesName(schema, actual.getFullName)
    } catch {
      // A plain Java enum has no declared Avro schema to identify its branch.
      case _: AvroRuntimeException => false
    }
}
