package com.sksamuel.avro4s

import java.nio.ByteBuffer
import java.time.{Instant, LocalDate, LocalDateTime, LocalTime, OffsetDateTime}
import java.util.UUID

import com.sksamuel.avro4s.avroutils.{ByteBufferHelper, SchemaHelper}
import com.sksamuel.avro4s.encoders.DirectPreparation
import com.sksamuel.avro4s.schemas.TimestampNanosLogicalType
import org.apache.avro.generic.{GenericData, GenericEnumSymbol, GenericFixed, IndexedRecord}
import org.apache.avro.LogicalTypes.{Decimal, TimestampMicros}
import org.apache.avro.util.Utf8
import org.apache.avro.{AvroTypeException, JsonProperties, Schema}
import org.apache.avro.Schema.Type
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
    case Some(x) => apply(x, if (schema.isNullable) DirectPreparation.optionElementSchema(schema) else schema)
    case choice: Either[?, ?] => either(choice, schema)(nested, nested)
    case x: Byte => Integer.valueOf(x.toInt)
    case x: Short => Integer.valueOf(x.toInt)
    case date: LocalDate => Encoder[LocalDate].encode(branch(schema, Type.INT))(date)
    case date: java.sql.Date => Encoder[java.sql.Date].encode(branch(schema, Type.INT))(date)
    case ts: java.sql.Timestamp => Encoder[java.sql.Timestamp].encode(branch(schema, Type.LONG))(ts)
    case dt: LocalDateTime => Encoder[LocalDateTime].encode(branch(schema, Type.LONG))(dt)
    case dt: OffsetDateTime => Encoder[OffsetDateTime].encode(branch(schema, Type.STRING))(dt)
    case time: LocalTime =>
      val target = if (schema.isUnion)
        schema.getTypes.asScala.find(_.getLogicalType.isInstanceOf[org.apache.avro.LogicalTypes.TimeMillis])
          .getOrElse(branch(schema, Type.LONG))
      else schema
      Encoder[LocalTime].encode(target)(time)
    case u: Utf8 => u.toString
    case uuid: UUID => uuid.toString
    case enumSymbol: GenericEnumSymbol[_] => enumSymbol.toString
    case instant: Instant =>
      val target = branch(schema, Type.LONG)
      // Use the writer's exact scaling and overflow checks for finer units.
      // Keep the 5.x millisecond defaults, including the MIN and MAX markers.
      if (target.getLogicalType.isInstanceOf[TimestampMicros] || TimestampNanosLogicalType.matches(target))
        Encoder[Instant].encode(target)(instant)
      else customInstantDefault(instant)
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
      x.foreach { case (k, v) => entries.put(k, nested(v, valueType)) }
      entries
    // @AvroFixed replaces the byte collection's BYTES schema at the field.
    // Both storage types use the same binary representation for defaults.
    case x: Iterable[_] if schema.getType == Type.FIXED ||
        (hasBranch(schema, Type.BYTES) && !hasBranch(schema, Type.ARRAY)) =>
      x.iterator.map(_.asInstanceOf[Byte]).toArray
    case x: Iterable[_] =>
      val element = branch(schema, Schema.Type.ARRAY).getElementType
      x.iterator.map(nested(_, element)).toList.asJava
    case bytes: Array[Byte] => bytes
    case x: Array[_] =>
      val element = branch(schema, Schema.Type.ARRAY).getElementType
      x.iterator.map(nested(_, element)).toList.asJava
    case p: Product => customDefault(p, schema) match {
      case CustomEnumDefault(symbol) => symbol
      case other => other
    }
    case v if isScalaEnumeration(v) => 
      customScalaEnumDefault(value)
    case _ => value.asInstanceOf[AnyRef]
  }

  // Avro 1.12.2 ResolvingGrammarGenerator.encode takes the first compatible
  // JSON shape. Schema.isValidDefault is less strict about the branch chosen.
  private def accepts(branch: Type, selected: Type): Boolean = branch match {
    case Type.NULL | Type.BOOLEAN => branch == selected
    case Type.INT | Type.LONG | Type.FLOAT | Type.DOUBLE =>
      selected == Type.INT || selected == Type.LONG || selected == Type.FLOAT || selected == Type.DOUBLE
    case Type.STRING | Type.BYTES | Type.FIXED =>
      selected == Type.STRING || selected == Type.BYTES || selected == Type.FIXED || selected == Type.ENUM
    // Avro tries complex branches unconditionally, including enums.
    case _ => true
  }

  private def nested(value: Any, schema: Schema): AnyRef = checkedUnion(apply(value, schema), schema)

  // The encoder produces an Avro datum. Schema defaults instead contain
  // untagged JSON values, with records as maps and binary strings as bytes.
  private[avro4s] def fromEncoded(datum: Any, target: Schema): AnyRef = {
    val value = datum match {
      case n: Byte => Integer.valueOf(n.toInt)
      case n: Short => Integer.valueOf(n.toInt)
      case other => other.asInstanceOf[AnyRef]
    }
    val schema = if (!target.isUnion) target else {
      val index = GenericData.get().resolveUnion(target, value)
      val selected = target.getTypes.get(index)
      if (target.getTypes.asScala.take(index).exists(s => accepts(s.getType, selected.getType)))
        throw new AvroTypeException(s"Avro cannot resolve the default to branch ${selected.getFullName}")
      selected
    }
    value match {
      case null => JsonProperties.NULL_VALUE
      case record: IndexedRecord =>
        val entries = new java.util.LinkedHashMap[String, Any]()
        schema.getFields.asScala.foreach { field =>
          entries.put(field.name(), fromEncoded(record.get(field.pos()), field.schema()))
        }
        CustomUnionDefault(schema.getFullName, entries)
      case items: java.util.Collection[?] =>
        items.asScala.iterator.map(fromEncoded(_, schema.getElementType)).toList.asJava
      case items: java.util.Map[?, ?] =>
        val entries = new java.util.LinkedHashMap[String, AnyRef]()
        items.asScala.foreach { case (k, v) => entries.put(k.toString, fromEncoded(v, schema.getValueType)) }
        entries
      case symbol: GenericEnumSymbol[?] => CustomUnionWithEnumDefault(schema.getName, symbol.toString, symbol.toString)
      case buffer: ByteBuffer => ByteBufferHelper.asArray(buffer)
      case fixed: GenericFixed => fixed.bytes()
      case text: CharSequence => text.toString
      case other => other
    }
  }

  // A nested default shares its schema with every other element or record.
  // The field's branch order is already fixed, so it cannot be changed here.
  private[avro4s] def checkedUnion(encoded: AnyRef, target: Schema): AnyRef = {
    if (target.isUnion) encoded match {
      case JsonProperties.NULL_VALUE =>
        val first = target.getTypes.asScala.find(s => accepts(s.getType, Type.NULL))
        if (!first.exists(_.getType == Type.NULL))
          throw new AvroTypeException("Avro cannot resolve the nested null default to the null branch")
      case record: CustomUnionDefault =>
        val first = target.getTypes.asScala.find(s => accepts(s.getType, Type.RECORD))
        if (!first.exists(s => s.getFullName == record.className || s.getName == record.className))
          throw new AvroTypeException(s"Avro cannot resolve the default to record ${record.className}")
      case _ =>
    }
    encoded
  }

  private[avro4s] def either[A, B](value: Either[A, B], schema: Schema)
                                 (left: (A, Schema) => AnyRef, right: (B, Schema) => AnyRef): AnyRef = {
    val (a, b) = SchemaHelper.eitherSchemas(schema, leftIsUnion = false, rightIsUnion = true)
    value match {
      case Left(x) => left(x, a)
      case Right(x) =>
        if (accepts(a.getType, b.getType))
          throw new AvroTypeException(s"Avro would try Left (${a.getFullName}) before the requested Right default")
        right(x, b)
    }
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

