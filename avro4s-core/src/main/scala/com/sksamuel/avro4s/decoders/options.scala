package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.Decoder
import com.sksamuel.avro4s.{DirectReader, GenericValueReader}
import org.apache.avro.io.{Decoder => AvroDecoder}
import com.sksamuel.avro4s.Encoder
import org.apache.avro.Schema

import scala.jdk.CollectionConverters.*

class OptionDecoder[T](decoder: Decoder[T]) extends Decoder[Option[T]] {

  override private[avro4s] def isOptionDecoder: Boolean = true
  override private[avro4s] def isTextDecoder: Boolean = decoder.isTextDecoder
  override private[avro4s] def absentValue: Option[() => Option[T]] = Some(() => None)

  override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => Option[T] =
    if (!(getClass eq classOf[OptionDecoder[?]]) || field.schema.getType == Schema.Type.NULL) super.decodeRaw(field)
    else {
      val element = decoder.decodeRaw(field.withoutNulls)
      value => if (value == null) None else Some(element(value))
    }

  override def decode(schema: Schema): Any => Option[T] = schema.getType match {
    case Schema.Type.NULL => _ => None
    case _ =>
      // Data that was written before the value became optional has the schema of the value itself.
      val decode = decoder.decode(if (FieldSchemas.isNullable(schema)) elementSchema(schema) else schema)
      { value => if (value == null) None else Some(decode(value)) }
  }

  private def elementSchema(schema: Schema): Schema = {
    // nullables must be encoded with a union of 2 elements, one of which is null
    require(schema.getTypes.size() >= 2, {
      "An option should be encoded with a UNION schema with at least 2 element types"
    })
    val (isNull, isNotNull) = schema.getTypes().asScala.toList.partition(_.getType() == Schema.Type.NULL)
    require(isNull.size == 1, s"exactly one of the schemas must be null (found ${isNull.size})")
    isNotNull match {
      case List(single) => single
      case more => Schema.createUnion(more.asJava)
    }
  }

  /**
    * Covers the usual two-branch union of null and one type, and the schema of the value itself.
    * Larger unions fall back: their element decoder expects the remaining union.
    * A branch whose logical type Avro converts falls back, because the converted value can be null.
    * A user's subclass falls back too, because it may override decode.
    */
  override def directReader(schema: Schema): DirectReader[Option[T]] =
    if (!(getClass eq classOf[OptionDecoder[?]])) super.directReader(schema)
    else if (schema.getType == Schema.Type.UNION && schema.getTypes.size == 2) {
      // Plain index checks: this runs once per stream, and asScala would allocate wrappers.
      val firstIsNull = schema.getTypes.get(0).getType == Schema.Type.NULL
      val secondIsNull = schema.getTypes.get(1).getType == Schema.Type.NULL
      val nullIndex = if (firstIsNull) 0 else 1
      val elementSchema = schema.getTypes.get(1 - nullIndex)
      if (firstIsNull != secondIsNull && !DirectReader.hasConversion(elementSchema))
        new OptionDirectReader[T](decoder.directReader(elementSchema), nullIndex)
      else super.directReader(schema)
    } else if (schema.getType == Schema.Type.UNION || schema.getType == Schema.Type.NULL || DirectReader.hasConversion(schema))
      super.directReader(schema)
    else
      // Data that was written before the value became optional. Its values are never null.
      DirectReader.mapped(decoder.directReader(schema), (value: T) => Some(value))
}

/** Reads the branch index. The null branch has no bytes. */
private final class OptionDirectReader[T](reader: DirectReader[T], nullIndex: Int) extends DirectReader[Option[T]] {
  override def read(in: AvroDecoder): Option[T] =
    if (GenericValueReader.unionIndex(in, 2) == nullIndex) {
      in.readNull()
      None
    } else Some(reader.read(in))
}

trait OptionDecoders:
  given[T](using decoder: Decoder[T]): Decoder[Option[T]] = new OptionDecoder[T](decoder)
