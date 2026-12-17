package com.sksamuel.avro4s.avroutils

import com.sksamuel.avro4s.{Avro4sConfigurationException, CustomUnionDefault, CustomUnionWithEnumDefault, FieldMapper}
import com.sksamuel.avro4s.Encoder.UnionType
import org.apache.avro.generic.GenericData
import org.apache.avro.util.Utf8
import org.apache.avro.{JsonProperties, Schema, SchemaBuilder}

import scala.util.matching.Regex

object SchemaHelper {

  import scala.collection.JavaConverters._

  // Avro 1.12 serialization can emit a name reference without rejecting a
  // conflicting definition. Export/container boundaries validate the complete
  // graph once. As in Avro 1.11, equivalence uses Schema.equals (not metadata
  // identity: e.g. doc/alias differences do not make definitions unequal).
  private[avro4s] def validateNames(root: Schema): Unit = {
    val seen = new java.util.IdentityHashMap[Schema, java.lang.Boolean]()
    val names = new java.util.HashMap[String, Schema]()
    val pending = new java.util.ArrayDeque[Schema]()
    pending.add(root)
    while (!pending.isEmpty) {
      val schema = pending.removeFirst()
      if (seen.put(schema, java.lang.Boolean.TRUE) == null) {
        schema.getType match {
          case Schema.Type.RECORD | Schema.Type.ENUM | Schema.Type.FIXED =>
            val previous = names.putIfAbsent(schema.getFullName, schema)
            if (previous != null && previous != schema)
              throw new org.apache.avro.SchemaParseException("Can't redefine: " + schema.getFullName)
          case _ =>
        }
        schema.getType match {
          case Schema.Type.RECORD => schema.getFields.asScala.foreach(field => pending.add(field.schema()))
          case Schema.Type.ARRAY => pending.add(schema.getElementType)
          case Schema.Type.MAP => pending.add(schema.getValueType)
          case Schema.Type.UNION => schema.getTypes.asScala.foreach(pending.add)
          case _ =>
        }
      }
    }
  }

  def matchPrimitiveName(fullName: String): Option[Schema] = fullName match {
    case "java.lang.Integer" => Some(Schema.create(Schema.Type.INT))
    case "java.lang.String" => Some(Schema.create(Schema.Type.STRING))
    case "java.lang.Long" => Some(Schema.create(Schema.Type.LONG))
    case "java.lang.Boolean" => Some(Schema.create(Schema.Type.BOOLEAN))
    case "java.lang.Double" => Some(Schema.create(Schema.Type.DOUBLE))
    case "java.lang.Float" => Some(Schema.create(Schema.Type.FLOAT))
    case _ => None
  }

  private val arrayTypeNamePattern: Regex = "scala.collection.immutable.::(__B)?".r

  /**
    * Given the full name of a record, locates the appropriate sub schema from the given union.
    */
  def extractTraitSubschema(fullName: String, union: Schema): Schema = matchPrimitiveName(fullName) getOrElse {
    if (union.getType != Schema.Type.UNION)
      throw new Avro4sConfigurationException(s"Can only extract subschemas from a UNION but was given $union")

    val types = union.getTypes
    val size = types.size

    if (size == 0) throw new Avro4sConfigurationException(s"Cannot extract subschema from empty UNION $union")

    // if we are looking for an array type then find "array" first
    // this is totally not FP but what the heck it's late and it's perfectly valid
    arrayTypeNamePattern.findFirstMatchIn(fullName) match {
      case Some(_) =>
        types.asScala.find(_.getType == Schema.Type.ARRAY).getOrElse {
          throw new Avro4sConfigurationException(s"Could not find array type to match $fullName")
        }
      case None =>
        // Finds the matching schema and keeps track a null type if any.
        // If the schema is size 2, and one of them is null, then the other type is returned, regardless of its name.
        // See https://github.com/sksamuel/avro4s/issues/268
        var result: Schema = null
        var nullIndex: Int = -1
        var i = 0
        while
          i < size && result == null
        do
          val s = types.get(i)
          if (s.getFullName == fullName) result = s
          else if (s.getType == Schema.Type.NULL) nullIndex = i
          i = i + 1

        if (result != null) { // Return the name based match
          result
        } else if (nullIndex != -1 && size == 2) { // Return the non null type.
          types.get(i - nullIndex)
        } else {
          throw new Avro4sConfigurationException(s"Cannot find subschema for type [$fullName] in ${union.getTypes}")
        }

    }
  }

  /**
  * Throws if the given schema is not suitable for use in a union of two.
  */
  def validateUnionOfTwoSchema(schema: Schema, typeName: String): Unit = {
    if (schema.getType != Schema.Type.UNION)
      throw new Avro4sConfigurationException(
        s"Schema type for $typeName encoders / decoders must be UNION, received $schema")
    if (schema.getTypes.size() != 2)
      throw new Avro4sConfigurationException(
        s"Schema for $typeName encoders / decoders must be a UNION of two types, received $schema")
  }

  /**
    * Returns the subschema used for a value of the first type in a union of two.
    */
  def getFirstFromUnionOfTwo(schema: Schema, typeName: String): Schema = {
    validateUnionOfTwoSchema(schema, typeName)
    schema.getTypes.get(0)
  }

  /**
    * Returns the subschema used for a value of the second type in a union of two.
    */
  def getSecondFromUnionOfTwo(schema: Schema, typeName: String): Schema = {
    validateUnionOfTwoSchema(schema, typeName)
    schema.getTypes.get(1)
  }

  /**
    * Throws if the given schema is not suitable for use in an either.
    */
  def validateEitherSchema(schema: Schema): Unit = validateUnionOfTwoSchema(schema, "Either")

  /** Bind two named sides to their supplied schemas without changing the wire order. */
  private[avro4s] def orderedPair(schema: Schema, typeName: String)
                                (isLeft: Schema => Boolean, isRight: Schema => Boolean): (Schema, Schema) = {
    validateUnionOfTwoSchema(schema, typeName)
    val first = schema.getTypes.get(0)
    val second = schema.getTypes.get(1)
    val forward = isLeft(first) && isRight(second)
    val reverse = isLeft(second) && isRight(first)
    if (forward == reverse)
      throw new Avro4sConfigurationException(
        s"Cannot uniquely match $typeName branches ${first.getFullName} and ${second.getFullName}")
    if (forward) (first, second) else (second, first)
  }

  /**
    * Returns the subschema used for a Left in an Either.
    */
  def extractEitherLeftSchema(schema: Schema): Schema = getFirstFromUnionOfTwo(schema, "Either")

  /**
    * Returns the subschema used for a Right in an Either.
    */
  def extractEitherRightSchema(schema: Schema): Schema = getSecondFromUnionOfTwo(schema, "Either")

  /**
    * A flattened Either with a derived record union on the right requires a
    * single non-null Left at index zero. A leading null can belong to an
    * Option on the left, so the boundary with Right would be ambiguous.
    * Two-branch schemas retain the public helpers' contract.
    */
  private[avro4s] def eitherSchemas(schema: Schema, leftIsUnion: Boolean, rightIsUnion: Boolean): (Schema, Schema) = {
    if (!leftIsUnion && rightIsUnion && schema.isUnion && schema.getTypes.size() > 2 &&
        schema.getTypes.get(0).getType != Schema.Type.NULL &&
        schema.getTypes.asScala.drop(1).forall(_.getType == Schema.Type.RECORD))
      (schema.getTypes.get(0), Schema.createUnion(schema.getTypes.asScala.drop(1).asJava))
    else (extractEitherLeftSchema(schema), extractEitherRightSchema(schema))
  }

  private[avro4s] final case class EitherBranches(left: Schema, right: Schema, leftIndex: Int)

  private[avro4s] def promotes(from: Schema.Type, to: Schema.Type): Boolean = {
    import Schema.Type.*
    (from, to) match {
      case (INT, LONG | FLOAT | DOUBLE) | (LONG, FLOAT | DOUBLE) | (FLOAT, DOUBLE) => true
      case _ => false
    }
  }

  private def widens(source: Schema, target: UnionType): Boolean =
    if (source.getProp("logicalType") != null) false
    else target match {
      case UnionType.Long => promotes(source.getType, Schema.Type.LONG)
      case UnionType.Float => promotes(source.getType, Schema.Type.FLOAT)
      case UnionType.Double => promotes(source.getType, Schema.Type.DOUBLE)
      case _ => false
    }

  // Keep a valid positional assignment, including two promotions. Otherwise
  // reverse only if both sides fit and at least one match is exact. For
  // [int, double] and Either[Double, Long], only the Long can take the int
  // while keeping the double on its exact side.
  private[avro4s] def bindEither(schema: Schema, leftIsUnion: Boolean, rightIsUnion: Boolean,
                                 left: UnionType, right: UnionType): EitherBranches = {
    val (first, second) = eitherSchemas(schema, leftIsUnion, rightIsUnion)
    val reverse =
      if (left.matches(first) || right.matches(second)) false
      else if (left.matches(second) && right.matches(first)) true
      else if (widens(first, left) && widens(second, right)) false
      else (left.matches(second) && widens(first, right)) || (right.matches(first) && widens(second, left))
    if (reverse) EitherBranches(second, first, 1)
    else EitherBranches(first, second, 0)
  }

  /**
    * Requires a UNION schema and will attempt to find a subschema that
    * matches the default value type. If one matches it will move that
    * schema to the head for compatibility with older readers.
    */
  def moveDefaultToHead(schema: Schema, default: Any): Schema = {
    if (schema.getType != Schema.Type.UNION)
      throw new Avro4sConfigurationException(s"Can handle UNION schemas only, but got $schema")
    val defaultType = default match {
      case _: String => Schema.Type.STRING
      case x if x.getClass.isEnum => Schema.Type.ENUM
      case _: Utf8 => Schema.Type.STRING
      case _: Long => Schema.Type.LONG
      case _: Int => Schema.Type.INT
      case _: Boolean => Schema.Type.BOOLEAN
      case _: Float => Schema.Type.FLOAT
      case _: Double => Schema.Type.DOUBLE
      case _: Array[Byte] => Schema.Type.BYTES
      case _: GenericData.EnumSymbol => Schema.Type.ENUM
      case _: java.util.Collection[_] => Schema.Type.ARRAY
      case _: java.util.Map[_, _] => Schema.Type.MAP
      case JsonProperties.NULL_VALUE => Schema.Type.NULL
      case Schema.Field.NULL_DEFAULT_VALUE => Schema.Type.NULL
      //      case CustomEnumDefault(_) => Schema.Type.ENUM
      case other => other
    }

    val branches = schema.getTypes.asScala
    // Two named branches may share a short name across namespaces. Move
    // only the selected branch, and preserve the relative order of the rest.
    def named(name: String): Option[Schema] = branches.find(_.getFullName == name).orElse {
      val matches = branches.filter(_.getName == name)
      if (matches.size == 1) matches.headOption else None
    }
    val selected = default match {
      case CustomUnionDefault(name, _) => named(name)
      case CustomUnionWithEnumDefault(name, _, _) => named(name)
      case _ => branches.find(_.getType == defaultType)
    }
    val ordered = selected.fold(branches)(first => first +: branches.filterNot(_ eq first))
    val result = Schema.createUnion(ordered.asJava)
    schema.getObjectProps.asScala.foreach { case (k, v) => result.addProp(k, v) }
    result
  }

  /**
    * Requires a UNION schema and will move the null schema to the head if it exists.
    * Otherwise returns the UNION as is.
    */
  def moveNullToHead(schema: Schema): Schema = {
    if (schema.getType != Schema.Type.UNION)
      throw new Avro4sConfigurationException(s"Can order types only in UNION, but got $schema")
    // Index loops over the Java list give the same order as the former
    // exists/partition/headOption ++ rest: the first null, then every non-null type.
    // They avoid the Scala wrappers, buffers and tuples on every optional field.
    val types = schema.getTypes
    var nullIndex = -1
    var i = 0
    while (nullIndex < 0 && i < types.size) {
      if (types.get(i).getType == Schema.Type.NULL) nullIndex = i
      i += 1
    }
    if (nullIndex >= 0) {
      val reordered = new java.util.ArrayList[Schema](types.size)
      reordered.add(types.get(nullIndex))
      i = 0
      while (i < types.size) {
        val t = types.get(i)
        if (t.getType != Schema.Type.NULL) reordered.add(t)
        i += 1
      }
      // Still a new union, as before: the field never shares the input union object.
      val result = Schema.createUnion(reordered)
      // getObjectProps builds a new map, so it is only called when there are props.
      if (schema.hasProps) schema.getObjectProps.asScala.foreach { case (k, v) => result.addProp(k, v) }
      result
    } else schema
  }

  /**
    * Creates a union schema type, with nested unions extracted, and duplicate nulls stripped.
    *
    * Union schemas can't contain other union schemas as a direct child,
    * so whenever we create a union, we need to check if our children are unions and flatten
    *
    * For example, an Option[SealedTrait], would result in a union of a union, so this must be
    * flattened into a single union.
    */
  def createSafeUnion(schemas: Schema*): Schema = {
    // Only a union has types. The former Try(schema.getTypes) threw an AvroRuntimeException
    // for every other schema, and its message rendered the whole schema as JSON.
    // Testing isUnion first gives the same result without the exception.
    val flattened = schemas.flatMap(schema => if (schema.isUnion) schema.getTypes.asScala else Seq(schema))
    val (nulls, rest) = flattened.partition(_.getType == Schema.Type.NULL)
    Schema.createUnion(nulls.headOption.toSeq ++ rest: _*)
  }

  def setError(schema: Schema): Schema =
    if (schema.getType == Schema.Type.RECORD) SchemaCopy(schema, error = true) else schema

  def mapNames(schema: Schema, mapper: FieldMapper): Schema =
    SchemaCopy(schema, mapper = Some(mapper))

  /** Overrides the namespace of every named type in this schema. */
  def overrideNamespace(schema: Schema, namespace: String): Schema =
    SchemaCopy(schema, namespace = Some(namespace))
}
