package com.sksamuel.avro4s

import java.nio.ByteBuffer
import java.time.{Instant, LocalDate}
import java.util.UUID

import com.sksamuel.avro4s.avroutils.ByteBufferHelper
import org.apache.avro.generic.{GenericEnumSymbol, GenericFixed}
import org.apache.avro.LogicalTypes.Decimal
import org.apache.avro.util.Utf8
import org.apache.avro.{JsonProperties, Schema}
import CustomDefaults._
import scala.collection.JavaConverters._

/**
  * When we set a default on an avro field, the type must match
  * the schema definition. For example, if our field has a schema
  * of type UUID, then the default must be a String, or for a schema
  * of Long, then the type must be a java Long and not a Scala long.
  *
  * This class will accept a scala value and convert it into a type
  * suitable for Avro and the provided schema.
  */
object DefaultResolver {

  private def hasBranch(schema: Schema, kind: Schema.Type): Boolean =
    schema.getType == kind || (schema.isUnion && schema.getIndexNamed(kind.getName) != null)

  private def branch(schema: Schema, kind: Schema.Type): Schema =
    if (schema.isUnion) schema.getTypes.asScala.find(_.getType == kind).getOrElse {
      throw new Avro4sConfigurationException(s"Missing $kind branch for default in $schema")
    } else schema

  def apply(value: Any, schema: Schema): AnyRef = value match {
    case None | null => JsonProperties.NULL_VALUE
    case Some(x) => apply(x, schema)
    case Left(x) => apply(x, schema)
    case Right(x) => apply(x, schema)
    case x: Byte => Integer.valueOf(x.toInt)
    case x: Short => Integer.valueOf(x.toInt)
    case date: LocalDate => Integer.valueOf(Math.toIntExact(date.toEpochDay))
    case u: Utf8 => u.toString
    case uuid: UUID => uuid.toString
    case enumSymbol: GenericEnumSymbol[_] => enumSymbol.toString
    case instant: Instant => customInstantDefault(instant)
    case fixed: GenericFixed => fixed.bytes()
    case bd: BigDecimal => decimalDefault(bd, schema)
    case byteBuffer: ByteBuffer => ByteBufferHelper.asArray(byteBuffer)
    case x: scala.Long => java.lang.Long.valueOf(x)
    case x: scala.Boolean => java.lang.Boolean.valueOf(x)
    case x: scala.Int => java.lang.Integer.valueOf(x)
    case x: scala.Double => java.lang.Double.valueOf(x)
    case x: scala.Float => java.lang.Float.valueOf(x)
    case x: Map[_, _] =>
      val valueType = branch(schema, Schema.Type.MAP).getValueType
      val entries = new java.util.LinkedHashMap[Any, AnyRef]()
      x.foreach { case (k, v) => entries.put(k, apply(v, valueType)) }
      entries
    case x: Iterable[_] if hasBranch(schema, Schema.Type.BYTES) && !hasBranch(schema, Schema.Type.ARRAY) =>
      x.iterator.map(_.asInstanceOf[Byte]).toArray
    case x: Iterable[_] =>
      val element = branch(schema, Schema.Type.ARRAY).getElementType
      x.iterator.map(apply(_, element)).toList.asJava
    case bytes: Array[Byte] => bytes
    case x: Array[_] =>
      val element = branch(schema, Schema.Type.ARRAY).getElementType
      x.iterator.map(apply(_, element)).toList.asJava
    case p: Product => 
    customDefault(p, schema)
    case v if isScalaEnumeration(v) => 
      customScalaEnumDefault(value)
    case _ => value.asInstanceOf[AnyRef]
  }

  // Avro maps each character of a bytes or fixed default to one byte. Let
  // Schema.Field render the unscaled bytes, using the same rounding, precision
  // checks and sign extension as a value that was actually written.
  private def decimalDefault(value: BigDecimal, schema: Schema): AnyRef = {
    val target =
      if (schema.isUnion) schema.getTypes.asScala.find(_.getLogicalType.isInstanceOf[Decimal]).getOrElse(schema)
      else schema
    if (target.getLogicalType.isInstanceOf[Decimal])
      Encoder[BigDecimal].encode(target)(value) match {
        case bytes: ByteBuffer => ByteBufferHelper.asArray(bytes)
        case fixed: GenericFixed => fixed.bytes()
      }
    else value.toString
  }
}

