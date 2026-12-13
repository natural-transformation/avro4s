package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder}
import com.sksamuel.avro4s.FieldMapper
import org.apache.avro.Schema

import scala.jdk.CollectionConverters.*

class OptionEncoder[T](encoder: Encoder[T]) extends Encoder[Option[T]] {

  private def forElement(schema: Schema): Encoder[T] = encoder match {
    case boxed: BoxEncoder[T] => boxed.forOption(schema)
    case _ => encoder
  }

  override def encode(schema: Schema): Option[T] => AnyRef = {
    // nullables must be encoded with a union of 2 elements, one of which is null
    require(schema.getType == Schema.Type.UNION, {
      "Options can only be encoded with a UNION schema"
    })
    require(schema.getTypes.size() >= 2, {
      "Options can only be encoded with a union schema with 2 or more types"
    })
    val (isNull, isNotNull) = schema.getTypes().asScala.toList.partition(_.getType() == Schema.Type.NULL)
    require(isNull.size == 1, s"exactly one of the schemas must be null (found ${isNull.size})")

    val elementSchema = isNotNull match {
      case List(single) => single
      case more => Schema.createUnion(more.asJava)
    }
    val elementEncoder = forElement(elementSchema).encode(elementSchema)
    { option => option.fold(null: AnyRef)(elementEncoder) }
  }

  // The same checks as encode, in the same order, with the same messages, and the same
  // element schema, computed without the Scala list conversions. See DirectPreparation.
  override def directWriter(schema: Schema): DirectWriter[Option[T]] =
    DirectWriter.onlyFor(this, classOf[OptionEncoder[?]], schema) {
      val element = DirectPreparation.optionElementSchema(schema)
      new OptionDirectWriter(this, schema, forElement(element).directWriter(element))
    }
}

trait OptionEncoders:
  given[T](using encoder: Encoder[T]): Encoder[Option[T]] = OptionEncoder[T](encoder)
