package com.sksamuel.avro4s

import _root_.cats.data.{NonEmptyList, NonEmptyVector, NonEmptyChain, Validated, ValidatedNel}
import org.apache.avro.Schema
import com.sksamuel.avro4s.avroutils.{SchemaCopy, SchemaHelper}
import com.sksamuel.avro4s.ImmutableRecord
import scala.language.implicitConversions
import scala.reflect.ClassTag
import org.apache.avro.generic.GenericData
import org.apache.avro.generic.GenericRecord

package object cats:

  import scala.collection.JavaConverters._

  private def nonEmptySchema[C, T](item: SchemaFor[T])(elements: C => Iterator[T]): SchemaFor[C] =
    new SchemaFor[C] {
      override val schema: Schema = Schema.createArray(item.schema)
      override private[avro4s] def resolveDefault(value: C, target: Schema): AnyRef =
        elements(value).map(item.nestedDefault(_, target.getElementType)).toList.asJava
    }

  given[T](using schemaFor: SchemaFor[T]): SchemaFor[NonEmptyList[T]] =
    nonEmptySchema[NonEmptyList[T], T](schemaFor)(_.toList.iterator)
  given[T](using schemaFor: SchemaFor[T]): SchemaFor[NonEmptyVector[T]] =
    nonEmptySchema[NonEmptyVector[T], T](schemaFor)(_.toVector.iterator)
  given[T](using schemaFor: SchemaFor[T]): SchemaFor[NonEmptyChain[T]] =
    nonEmptySchema[NonEmptyChain[T], T](schemaFor)(_.toChain.iterator)

  // Keep the SchemaFor parameters for binary compatibility. The supplied array
  // schema can override the derived item type or namespace.
  given[T](using encoder: Encoder[T], schemaFor: SchemaFor[T]): Encoder[NonEmptyList[T]] = new Encoder[NonEmptyList[T]] :
    override def encode(schema: Schema): NonEmptyList[T] => AnyRef = {
      require(schema.getType == Schema.Type.ARRAY)
      val encode = encoder.encode(schema.getElementType)
      { value => value.map(encode).toList.asJava }
    }

  given[T](using encoder: Encoder[T], schemaFor: SchemaFor[T]): Encoder[NonEmptyVector[T]] = new Encoder[NonEmptyVector[T]] :
    override def encode(schema: Schema): NonEmptyVector[T] => AnyRef = {
      require(schema.getType == Schema.Type.ARRAY)
      val encode = encoder.encode(schema.getElementType)
      { value => value.map(encode).toVector.asJava }
    }

  given[T](using encoder: Encoder[T], schemaFor: SchemaFor[T]): Encoder[NonEmptyChain[T]] = new Encoder[NonEmptyChain[T]] :
    override def encode(schema: Schema): NonEmptyChain[T] => AnyRef = {
      require(schema.getType == Schema.Type.ARRAY)
      val encode = encoder.encode(schema.getElementType)
      { value => value.map(encode).toNonEmptyList.toList.asJava }
    }

  given[T](using decoder: Decoder[T]): Decoder[NonEmptyList[T]] = new Decoder[NonEmptyList[T]] :
    override def decode(schema: Schema): Any => NonEmptyList[T] = {
      require(schema.getType == Schema.Type.ARRAY)
      val decode = decoder.decode(schema.getElementType)
      { value =>
        value match {
          case array: Array[_] => NonEmptyList.fromListUnsafe(array.toList.map(decode))
          case list: java.util.Collection[_] => NonEmptyList.fromListUnsafe(list.asScala.map(decode).toList)
          case other => sys.error("Unsupported type " + other)
        }
      }
    }

  given[T](using decoder: Decoder[T]): Decoder[NonEmptyVector[T]] = new Decoder[NonEmptyVector[T]] :
    override def decode(schema: Schema): Any => NonEmptyVector[T] = {
      require(schema.getType == Schema.Type.ARRAY)
      val decode = decoder.decode(schema.getElementType)
      { value =>
        value match {
          case array: Array[_] => NonEmptyVector.fromVectorUnsafe(array.toVector.map(decode))
          case list: java.util.Collection[_] => NonEmptyVector.fromVectorUnsafe(list.asScala.map(decode).toVector)
          case other => sys.error("Unsupported type " + other)
        }
      }
    }

  given[T](using decoder: Decoder[T]): Decoder[NonEmptyChain[T]] = new Decoder[NonEmptyChain[T]] :
    override def decode(schema: Schema): Any => NonEmptyChain[T] = {
      require(schema.getType == Schema.Type.ARRAY)
      val decode = decoder.decode(schema.getElementType)
      { value =>
        value match {
          case array: Array[_] => NonEmptyChain.fromSeq(array.toList.map(decode)).get
          case list: java.util.Collection[_] => NonEmptyChain.fromSeq(list.asScala.map(decode).toList).get
          case other => sys.error("Unsupported type " + other)
        }
      }
    }

  extension (name: String)
    def removeSpecialCharacters: String = name.replace('$', '.').replace(".", "_")

  given [E, T] (using eSchemaFor: SchemaFor[E], eClassTag: ClassTag[E], tSchemaFor: SchemaFor[T], tClassTag: ClassTag[T]): SchemaFor[Validated[E, T]] = 
    val schemaNameforInvalid = s"InvalidWrapper__${eClassTag}".removeSpecialCharacters
    val schemaForInvalid = Schema.createRecord(name = schemaNameforInvalid, doc = null, namespace = "com.sksamuel.avro4s.cats", isError = false)
    schemaForInvalid.setFields(Seq(new Schema.Field("value", eSchemaFor.schema)).asJava)

    val schemaNameforValid = s"ValidWrapper__${tClassTag}".removeSpecialCharacters
    val schemaForValid = Schema.createRecord(name = schemaNameforValid, doc = null, namespace = "com.sksamuel.avro4s.cats", isError = false)
    schemaForValid.setFields(Seq(new Schema.Field("value", tSchemaFor.schema)).asJava)
    SchemaFor(
      Schema.createUnion(
        List(
          schemaForInvalid,
          schemaForValid
        ).asJava
      )
    )

  // The wrapper name identifies the side even when the two payloads have identical schemas.
  private def validatedBranches(union: Schema): (Schema, Schema) = {
    SchemaHelper.validateUnionOfTwoSchema(union, "Validated")
    val first = union.getTypes.get(0)
    val second = union.getTypes.get(1)
    def wrapper(s: Schema, prefix: String) = s.getType == Schema.Type.RECORD && s.getName.startsWith(prefix)
    if (wrapper(first, "InvalidWrapper") && wrapper(second, "ValidWrapper")) (first, second)
    else if (wrapper(second, "InvalidWrapper") && wrapper(first, "ValidWrapper")) (second, first)
    else throw new Avro4sConfigurationException("Validated requires one InvalidWrapper and one ValidWrapper record")
  }

  private def valueField(wrapper: Schema): Schema.Field = {
    val field = SchemaCopy.fieldFor(wrapper, "value")
    if (field == null)
      throw new Avro4sConfigurationException(s"Missing value field in Validated wrapper ${wrapper.getFullName}")
    field
  }

  private def wrap[A](wrapper: Schema, encoder: Encoder[A], value: A): GenericRecord = {
    val field = valueField(wrapper)
    val record = new GenericData.Record(wrapper)
    record.put(field.pos(), encoder.encode(field.schema())(value))
    record
  }

  private def unwrap[A](record: GenericRecord, decoder: Decoder[A]): A = {
    // A raw record can have another schema than the one the decoder was prepared with.
    val field = valueField(record.getSchema)
    decoder.decode(field.schema())(record.get(field.pos()))
  }

  given [E, T] (using eEncoder: Encoder[E], eSchemaFor: SchemaFor[E], tEncoder: Encoder[T], tSchemaFor: SchemaFor[T]): Encoder[Validated[E, T]] =
    new Encoder[Validated[E, T]] {
      override def encode(schema: Schema): Validated[E, T] => AnyRef = {
        val (invalidSchema, validSchema) = validatedBranches(schema)
        value => value match {
          case Validated.Invalid(e) => wrap(invalidSchema, eEncoder, e)
          case Validated.Valid(t) => wrap(validSchema, tEncoder, t)
        }
      }
    }

  given [E, T] (using eClassTag: ClassTag[E], eDecoder: Decoder[E], eSchemaFor: SchemaFor[E], tClassTag: ClassTag[T], tDecoder: Decoder[T], tSchemaFor: SchemaFor[T]): Decoder[Validated[E, T]] = 
    new Decoder[Validated[E, T]] {
      override def decode(schema: Schema): Any => Validated[E, T] = {
        require(schema.getType == Schema.Type.UNION)

        value => {
          value match {
            case v: GenericRecord if v.getSchema.getName.startsWith("InvalidWrapper") =>
              Validated.Invalid(unwrap(v, eDecoder))
            case v: GenericRecord if v.getSchema.getName.startsWith("ValidWrapper") =>
              Validated.Valid(unwrap(v, tDecoder))
            case _ =>
              throw new Avro4sDecodingException(
                s"Could not decode $value into cats.data.Validated[${eClassTag}, ${tClassTag}]",
                value
              )
          }
        }
      }
    }
