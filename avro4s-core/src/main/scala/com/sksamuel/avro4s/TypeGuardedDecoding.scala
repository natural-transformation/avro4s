package com.sksamuel.avro4s

import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.specific.SpecificData

import java.nio.ByteBuffer
import org.apache.avro.generic.{GenericContainer, GenericFixed}
import org.apache.avro.util.Utf8

import java.util.UUID

trait TypeGuardedDecoding[T] extends Serializable {
  def guard(schema: Schema): PartialFunction[Any, Boolean]

  // Only built-in numeric guards admit a smaller physical number as a
  // promotion. User guards retain their normal left-to-right precedence.
  private[avro4s] def promotes(value: Any): Boolean = false
}

object TypeGuardedDecoding {

  def apply[T](using g: TypeGuardedDecoding[T]): TypeGuardedDecoding[T] = g

  given TypeGuardedDecoding[String] = new TypeGuardedDecoding[String] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = text(schema)

  given TypeGuardedDecoding[Boolean] = new TypeGuardedDecoding[Boolean] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Boolean => true
    }

  given TypeGuardedDecoding[Double] = new TypeGuardedDecoding[Double] :
    override private[avro4s] def promotes(value: Any): Boolean = value.isInstanceOf[Float]
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Double => true
      case v: Float => true
    }

  given TypeGuardedDecoding[Float] = new TypeGuardedDecoding[Float] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Float => true
    }

  given TypeGuardedDecoding[Long] = new TypeGuardedDecoding[Long] :
    override private[avro4s] def promotes(value: Any): Boolean = value.isInstanceOf[Int]
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Long => true
      case v: Int => true
      case v: Short => true
      case v: Byte => true
    }

  given TypeGuardedDecoding[Int] = new TypeGuardedDecoding[Int] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: Int => true
    }

  given TypeGuardedDecoding[Short] = new TypeGuardedDecoding[Short] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case _: (Int | Short) => true
    }

  given TypeGuardedDecoding[Byte] = new TypeGuardedDecoding[Byte] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case _: (Int | Byte) => true
    }

  given TypeGuardedDecoding[UUID] = new TypeGuardedDecoding[UUID] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = text(schema)

  given[T]: TypeGuardedDecoding[Map[String, T]] = new TypeGuardedDecoding[Map[String, T]] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = {
      case v: java.util.Map[_, _] => true
    }

  given TypeGuardedDecoding[Array[Byte]] = new TypeGuardedDecoding[Array[Byte]] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = binary(schema)

  given TypeGuardedDecoding[ByteBuffer] = new TypeGuardedDecoding[ByteBuffer] :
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

  given[T]: TypeGuardedDecoding[List[T]] = new TypeGuardedDecoding[List[T]] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = collection(schema)

  given[T]: TypeGuardedDecoding[Seq[T]] = new TypeGuardedDecoding[Seq[T]] :
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = collection(schema)

  private def collection(schema: Schema): PartialFunction[Any, Boolean] =
    if (schema.getType == Schema.Type.BYTES || schema.getType == Schema.Type.FIXED)
      binary(schema)
    else {
      case v: Array[_] => true
      case v: java.util.Collection[_] => true
      case v: Iterable[_] => true
    }

  given[T]: TypeGuardedDecoding[T] = new TypeGuardedDecoding[T] :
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
