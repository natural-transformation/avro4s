package com.sksamuel.avro4s

import _root_.cats.data.{NonEmptyList, NonEmptyVector, NonEmptyChain, Validated, ValidatedNel}
import org.apache.avro.Schema
import com.sksamuel.avro4s.avroutils.{SchemaCopy, SchemaHelper}
import com.sksamuel.avro4s.decoders.FieldSchemas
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

  private def nonEmptyDecoder[T, C](item: Decoder[T])(build: Iterator[T] => C): Decoder[C] =
    new Decoder[C] {
      override def decode(schema: Schema): Any => C = {
        require(schema.getType == Schema.Type.ARRAY)
        elements(item.decode(schema.getElementType))
      }

      override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => C =
        if (field.schema.getType == Schema.Type.ARRAY) elements(item.decodeRaw(field.child))
        else decode(field.schema)

      private def elements(read: Any => T): Any => C = {
        case array: Array[_] => build(array.iterator.map(read))
        case list: java.util.Collection[_] => build(list.asScala.iterator.map(read))
        case other => sys.error("Unsupported type " + other)
      }
    }

  given[T](using decoder: Decoder[T]): Decoder[NonEmptyList[T]] =
    nonEmptyDecoder(decoder)(items => NonEmptyList.fromListUnsafe(items.toList))
  given[T](using decoder: Decoder[T]): Decoder[NonEmptyVector[T]] =
    nonEmptyDecoder(decoder)(items => NonEmptyVector.fromVectorUnsafe(items.toVector))
  given[T](using decoder: Decoder[T]): Decoder[NonEmptyChain[T]] =
    nonEmptyDecoder(decoder)(items => NonEmptyChain.fromSeq(items.toList).get)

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
  private def isInvalid(s: Schema): Boolean = s.getType == Schema.Type.RECORD && s.getName.startsWith("InvalidWrapper")
  private def isValid(s: Schema): Boolean = s.getType == Schema.Type.RECORD && s.getName.startsWith("ValidWrapper")

  private def validatedBranches(union: Schema): (Schema, Schema) =
    SchemaHelper.orderedPair(union, "Validated")(isInvalid, isValid)

  private def valueField(wrapper: Schema, mappedName: String = "value", aliases: List[String] = Nil): Schema.Field = {
    val original = SchemaCopy.fieldFor(wrapper, "value")
    val field = if (original == null) wrapper.getField(mappedName) else original
    if (field != null) return field

    // A nested reader keeps the supplied spelling as an alias on its derived
    // field. A canonical record has only that spelling, without the mapping.
    val matches = aliases.iterator.map(SchemaCopy.fieldFor(wrapper, _)).filter(_ != null)
    val first = matches.nextOption().getOrElse {
      throw new Avro4sConfigurationException(s"Missing value field in Validated wrapper ${wrapper.getFullName}")
    }
    if (matches.exists(_ ne first))
      throw new Avro4sConfigurationException(s"Ambiguous value field aliases in Validated wrapper ${wrapper.getFullName}")
    first
  }

  // Validate both wrapper layouts at preparation. Prepare each child only
  // once it is used, so an unsupported payload cannot disable its sibling.
  private def wrap[A](wrapper: Schema, encoder: Encoder[A], derived: SchemaFor[A]): A => GenericRecord = {
    val field = valueField(wrapper)
    val pos = field.pos()
    val supplied = field.schema()
    val nullable = FieldSchemas.isNullable(supplied)
    lazy val encode = encoder.encode(ValidatedPayload.codecSchema(supplied, derived.schema, writing = true))
    value => {
      val payload = encode(value)
      if (payload == null && !nullable)
        throw new Avro4sEncodingException(s"Validated wrapper ${wrapper.getFullName} requires a non-null value")
      val record = new GenericData.Record(wrapper)
      record.put(pos, payload)
      record
    }
  }

  private def unwrap[A](wrapper: Schema, decoder: Decoder[A], derived: SchemaFor[A]): GenericRecord => A = {
    val field = valueField(wrapper)
    val pos = field.pos()
    val name = field.name()
    val aliases = field.aliases().asScala.toList
    val supplied = field.schema()
    val policy = StrictDecoding.current
    lazy val expected = ValidatedPayload.codecSchema(supplied, derived.schema, writing = false)
    // Lazy collections can force this child long after the enclosing policy has returned.
    def prepare(wire: Schema) = StrictDecoding.withPolicy(policy) {
      decoder.withPolicy(policy).decodeRaw(FieldSchemas.RawField(wire, expected))
    }
    lazy val decode = prepare(supplied)
    record =>
      if (record.getSchema eq wrapper) decode(record.get(pos))
      else {
        val actual = valueField(record.getSchema, name, aliases)
        val read = if (actual.schema() eq supplied) decode else prepare(actual.schema())
        read(record.get(actual.pos()))
      }
  }

  given [E, T] (using eEncoder: Encoder[E], eSchemaFor: SchemaFor[E], tEncoder: Encoder[T], tSchemaFor: SchemaFor[T]): Encoder[Validated[E, T]] =
    new Encoder[Validated[E, T]] {
      override def encode(schema: Schema): Validated[E, T] => AnyRef = {
        val (invalidSchema, validSchema) = validatedBranches(schema)
        val invalid = wrap(invalidSchema, eEncoder, eSchemaFor)
        val valid = wrap(validSchema, tEncoder, tSchemaFor)
        value => value match {
          case Validated.Invalid(e) => invalid(e)
          case Validated.Valid(t) => valid(t)
        }
      }
    }

  given [E, T] (using eClassTag: ClassTag[E], eDecoder: Decoder[E], eSchemaFor: SchemaFor[E], tClassTag: ClassTag[T], tDecoder: Decoder[T], tSchemaFor: SchemaFor[T]): Decoder[Validated[E, T]] = 
    new Decoder[Validated[E, T]] {
      override def decode(schema: Schema): Any => Validated[E, T] = {
        val (invalidSchema, validSchema) = validatedBranches(schema)
        val invalid = unwrap(invalidSchema, eDecoder, eSchemaFor)
        val valid = unwrap(validSchema, tDecoder, tSchemaFor)

        value => {
          value match {
            case v: GenericRecord if isInvalid(v.getSchema) => Validated.Invalid(invalid(v))
            case v: GenericRecord if isValid(v.getSchema) => Validated.Valid(valid(v))
            case _ =>
              throw new Avro4sDecodingException(
                s"Could not decode $value into cats.data.Validated[${eClassTag}, ${tClassTag}]",
                value
              )
          }
        }
      }
    }
