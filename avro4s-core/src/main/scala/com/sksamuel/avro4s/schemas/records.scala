package com.sksamuel.avro4s.schemas

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.{ArrayNode, DoubleNode, FloatNode, IntNode, LongNode, ObjectNode}
import com.sksamuel.avro4s.avroutils.{SchemaCopy, SchemaHelper}
import com.sksamuel.avro4s.typeutils.{Annotations, Names}
import com.sksamuel.avro4s.{CustomDefaults, DefaultResolver, SchemaFor}
import magnolia1.CaseClass
import org.apache.avro.{AvroRuntimeException, AvroTypeException, Schema, SchemaBuilder}
import org.apache.avro.util.internal.{Accessor, JacksonUtils}
import scala.jdk.CollectionConverters._
import org.apache.avro.JsonProperties
import com.sksamuel.avro4s.{CustomUnionDefault, CustomEnumDefault, CustomUnionWithEnumDefault}
import com.sksamuel.avro4s.CustomDefaults.UserConvertedValue

object Records:

  def schema[T](ctx: CaseClass[SchemaFor, T]): SchemaFor[T] = {

    val annos = Annotations(ctx)
    val naming = Names(ctx.typeInfo, annos)
    val error = annos.error

    val record = Schema.createRecord(
      // Same as replaceAll("[^a-zA-Z0-9_]", "") and replaceAll("[^a-zA-Z0-9_.]", ""),
      // but valid names skip the regex (see Names.sanitizeName).
      Names.sanitizeName(naming.name),
      annos.doc.orNull,
      Names.sanitizeNamespace(naming.namespace),
      error
    )

    // A plain loop fills the Java list that setFields copies.
    // It replaces params.toList.flatMap(...).asJava, which built a List, an Option
    // per field and a Java wrapper on every derivation. Fields keep the parameter
    // order and are built in the same order as before.
    val params = ctx.params
    val fields = new java.util.ArrayList[Schema.Field](params.length)
    var i = 0
    while (i < params.length) {
      val param = params(i)
      val fieldAnnos = Annotations(param.annotations)
      if (!fieldAnnos.transient) {
        val doc = fieldAnnos.doc //.orElse(valueTypeDoc).orNull
        //        val doc = valueTypeDoc(ctx, param)
        fields.add(buildSchemaField(param, fieldAnnos, record, doc))
      }
      i += 1
    }
    record.setFields(fields)

    // Skipped when empty: foreach would still allocate its closure.
    val aliases = annos.aliases
    if (aliases.nonEmpty) aliases.foreach(record.addAlias)
    val props = annos.props
    if (props.nonEmpty) props.foreach { case (k, v) => record.addProp(k: String, v: AnyRef) }

    new SchemaFor[T] {
      override def schema: Schema = record

      // Only a live derivation needs Magnolia and the field typeclasses.
      // Serializing the completed schema also works for stateful converters.
      private def writeReplace(): AnyRef = SchemaFor[T](record)

      override private[avro4s] def resolveDefault(value: T, target: Schema): AnyRef = {
        val entries = new java.util.LinkedHashMap[String, Any]()
        for (param <- ctx.params) {
          val annotations = Annotations(param.annotations)
          if (!annotations.transient) {
            val name = getOr(annotations.name, param.label)
            val field = SchemaCopy.fieldFor(target, name)
            if (field == null)
              throw new AvroTypeException(s"No field '$name' in default for ${target.getFullName}")
            entries.put(field.name(), param.typeclass.nestedDefault(param.deref(value), field.schema()))
          }
        }
        CustomUnionDefault(target.getFullName, entries)
      }
    }
  }

  // Option.getOrElse and Option.fold take by-name arguments. Scala 3 allocates a
  // closure for them on every call, even when the Option is None. These helpers
  // take plain arguments, so the common no-annotation case allocates nothing.
  private def getOr[A](option: Option[A], fallback: A): A =
    if (option.isDefined) option.get else fallback

  private def isDecimalDefault(value: Any): Boolean = value match {
    case _: BigDecimal | Some(_: BigDecimal) => true
    case _ => false
  }

  private def isEitherDefault(value: Any): Boolean = value match {
    case _: Either[?, ?] | Some(_: Either[?, ?]) => true
    case _ => false
  }

  private inline def withDefaultContext[A](record: Schema, name: String)(inline body: A): A =
    try body
    catch {
      case e: (AvroRuntimeException | ArithmeticException | IllegalArgumentException) =>
        throw new AvroTypeException(
          s"Invalid default for field '${record.getFullName}.$name'. ${e.getMessage}. " +
            "Check the default against the field schema. For a wrapper type, use .withEncoderDefaults on its SchemaFor. " +
            "Use @AvroNoDefault to omit the schema default.", e)
    }

  private def buildSchemaField[T](param: CaseClass.Param[SchemaFor, T],
                                  //                                                        baseSchema: Schema,
                                  fieldAnnos: Annotations,
                                  containingRecord: Schema,
                                  //                                                        fieldMapper: FieldMapper,
                                  valueTypeDoc: Option[String]): Schema.Field = {

    val schemaFor = param.typeclass
    val baseSchema = schemaFor.schema

    val name = getOr(fieldAnnos.name, param.label)
    val annotatedDoc = fieldAnnos.doc
    val doc = (if (annotatedDoc.isDefined) annotatedDoc else valueTypeDoc).orNull
    val aliases = fieldAnnos.aliases
    val props = fieldAnnos.props

    // if we have annotated with @AvroFixed then we override the type and change it to a Fixed schema
    // if someone puts @AvroFixed on a complex type, it makes no sense, but that's their cross to bear
    val schema = fieldAnnos.fixed match {
      case Some(size) =>
        // the field may have its own namespace from an avro annotation
        val fieldNamespace = getOr(fieldAnnos.namespace, containingRecord.getNamespace)
        SchemaBuilder.fixed(name).doc(doc).namespace(fieldNamespace).size(size)
      case None => baseSchema
    }

    // The default comes from the code unless @AvroNoDefault is present.
    // A custom SchemaFor can convert it first. The evaluation order is as before:
    // nothing is read with @AvroNoDefault, otherwise the converter and then param.default.
    // A match replaces the former local lazy vals and Option.fold, which allocated
    // two LazyRefs and closures for every field.
    val default: Option[Any] =
      if (fieldAnnos.nodefault) None
      else schemaFor.defaultValueConverter match {
        case None => param.default
        case Some(f) => param.default.map(d => UserConvertedValue(f(d)))
      }

    // if our default value is null, then we should change the type to be nullable even if we didn't use option
    val schemaWithPossibleNull = if (default.contains(null) && schema.getType != Schema.Type.UNION) {
      SchemaBuilder.unionOf().`type`(schema).and().`type`(Schema.create(Schema.Type.NULL)).endUnion()
    } else schema

    // the default value may be none, in which case it was not defined, or Some(null), in which case it was defined
    // and set to null, or something else, in which case it's a non null value
    val encodedDefault = withDefaultContext(containingRecord, name) {
      default match {
        case None => null
        case Some(None) => JsonProperties.NULL_VALUE
        case Some(null) => JsonProperties.NULL_VALUE
        case Some(UserConvertedValue(jsonNode)) => UserConvertedValue(jsonNode)
        case Some(other) =>
          schemaFor.resolveDefault(other.asInstanceOf[param.PType], schema)
      }
    }

    // Put the matching branch first for readers that require first-branch defaults.
    // if there is no default then we'll move null to head (if present)
    // otherwise left as is
    // (The type is tested first instead of matching on a (type, default) tuple,
    // which allocated a Tuple2 for every field.)
    val schemaWithOrderedUnion =
      if (schemaWithPossibleNull.getType != Schema.Type.UNION) schemaWithPossibleNull
      // Either codecs prepare their children in left/right order. Avro 1.12
      // accepts a matching default on a later branch.
      else if (default.exists(isEitherDefault)) schemaWithPossibleNull
      else encodedDefault match {
        case _: UserConvertedValue => schemaWithPossibleNull
        case null =>
          SchemaHelper.moveNullToHead(schemaWithPossibleNull)
        case JsonProperties.NULL_VALUE =>
          SchemaHelper.moveNullToHead(schemaWithPossibleNull)
        // 5.3.0's textual decimal defaults left bytes and fixed in their declared
        // positions. Keep those wire indices. Avro 1.12 accepts a later matching branch.
        case _: Array[Byte] if default.exists(isDecimalDefault) =>
          schemaWithPossibleNull
        case record: CustomUnionDefault =>
          // 5.3.0 compared the Scala class name with each Avro name. In
          // particular, a renamed optional record kept its null-first tags.
          def markerFor(p: Product): CustomUnionDefault = p match {
            // Specialized Tuple2 classes and anonymous enum singletons
            // have JVM names unrelated to the selected Avro branch.
            case _: Tuple2[?, ?] | _: scala.reflect.Enum => record
            case _ =>
              val name = CustomDefaults.trimmedClassName(p)
              if (record.className.endsWith("." + name)) record else record.copy(className = name)
          }
          val marker = default match {
            case Some(Some(p: Product)) => markerFor(p)
            case Some(p: Product) => markerFor(p)
            case _ => record
          }
          val ordered = SchemaHelper.moveDefaultToHead(schemaWithPossibleNull, marker)
          withDefaultContext(containingRecord, name) {
            DefaultResolver.checkedUnion(record, ordered)
          }
          ordered
        case defaultValue =>
          SchemaHelper.moveDefaultToHead(schemaWithPossibleNull, defaultValue)
      }

    // the field can override the containingNamespace if the AvroNamespace annotation is present on the field
    // we may have annotated our field with @AvroNamespace so this containingNamespace should be applied
    // to any schemas we have generated for this field
    val schemaWithResolvedNamespace = fieldAnnos.namespace match {
      case Some(namespace) => SchemaHelper.overrideNamespace(schemaWithOrderedUnion, namespace)
      case None => schemaWithOrderedUnion
    }

    // if the field is annotated with @AvroError then the resulting schema (if a record) is set to error
    val schemaWithResolvedError = if (fieldAnnos.error)
      SchemaHelper.setError(schemaWithResolvedNamespace)
    else
      schemaWithResolvedNamespace

    val field =
      if default.isEmpty then new Schema.Field(name, schemaWithResolvedError, doc)
      else
        val value = encodedDefault match {
          case CustomUnionDefault(_, m) => m
          case CustomEnumDefault(m) => m
          case CustomUnionWithEnumDefault(_, _, m) => m
          case UserConvertedValue(converted) => converted
          case other => other
        }
        // Select the union branch using the Scala value first. Only the JSON
        // node stored in the field needs the parser's numeric representation.
        if (value == null || (value eq Schema.Field.NULL_DEFAULT_VALUE))
          new Schema.Field(name, schemaWithResolvedError, doc, value)
        else
          val node = normalizeNumbers(JacksonUtils.toJsonNode(value))
          Accessor.createField(name, schemaWithResolvedError, doc, node, true, Schema.Field.Order.ASCENDING)

    // Skipped when empty: foreach would still allocate its closure.
    if (props.nonEmpty) props.foreach { case (k, v) => field.addProp(k, v: AnyRef) }
    if (aliases.nonEmpty) aliases.foreach(field.addAlias)
    field
  }

  // Schema.Field equality includes the Jackson node type. Parsing the same
  // JSON produces IntNodes for small integers and DoubleNodes for floats.
  // Work on the fresh JSON tree, leaving caller-owned defaults untouched.
  private[avro4s] def normalizeNumbers(node: JsonNode): JsonNode = node match {
    case n: LongNode if n.canConvertToInt => IntNode.valueOf(n.intValue())
    // Widening the binary float directly would change the printed decimal.
    case n: FloatNode => DoubleNode.valueOf(java.lang.Double.parseDouble(n.asText()))
    case array: ArrayNode =>
      var i = 0
      while (i < array.size()) {
        array.set(i, normalizeNumbers(array.get(i)))
        i += 1
      }
      array
    case obj: ObjectNode =>
      val fields = obj.properties().iterator()
      while (fields.hasNext) {
        val entry = fields.next()
        entry.setValue(normalizeNumbers(entry.getValue))
      }
      obj
    case _ => node
  }


// package com.sksamuel.avro4s.schemas

// import com.sksamuel.avro4s.avroutils.SchemaHelper
// import com.sksamuel.avro4s.typeutils.{Annotations, Names}
// import com.sksamuel.avro4s.{DefaultResolver, FieldMapper, SchemaFor}
// import magnolia1.CaseClass
// import org.apache.avro.{JsonProperties, Schema, SchemaBuilder}
// import scala.jdk.CollectionConverters.*

// object Records:

//   def schema[T](ctx: CaseClass[SchemaFor, T]): SchemaFor[T] = {

//     val annos = Annotations(ctx)
//     val naming = Names(ctx.typeInfo, annos)
//     val error = annos.error

//     val record = Schema.createRecord(
//       naming.name.replaceAll("[^a-zA-Z0-9_]", ""),
//       annos.doc.orNull,
//       naming.namespace.replaceAll("[^a-zA-Z0-9_.]", ""),
//       error
//     )

//     val fields = ctx.params.toList.flatMap { param =>
//       val fieldAnnos = Annotations(param.annotations)
//       if (fieldAnnos.transient) None
//       else {
//         val doc = fieldAnnos.doc //.orElse(valueTypeDoc).orNull
//         //        val doc = valueTypeDoc(ctx, param)
//         Some(buildSchemaField(param, fieldAnnos, record.getNamespace, doc))
//       }
//     }
//     record.setFields(fields.asJava)

//     annos.aliases.foreach(record.addAlias)
//     annos.props.foreach { case (k, v) => record.addProp(k: String, v: AnyRef) }

//     new SchemaFor[T] {
//       override def schema: Schema = record
//     }
//   }

//   private def buildSchemaField[T](param: CaseClass.Param[SchemaFor, T],
//                                   //                                                        baseSchema: Schema,
//                                   fieldAnnos: Annotations,
//                                   containingNamespace: String,
//                                   //                                                        fieldMapper: FieldMapper,
//                                   valueTypeDoc: Option[String]): Schema.Field = {

//     val baseSchema = param.typeclass.schema

//     val name = fieldAnnos.name.getOrElse(param.label)
//     val doc = fieldAnnos.doc.orElse(valueTypeDoc).orNull
//     val aliases = fieldAnnos.aliases
//     val props = fieldAnnos.props

//     // the field may have its own namespace from an avro annotation
//     val fieldNamespace = fieldAnnos.namespace.getOrElse(containingNamespace)

//     // if we have annotated with @AvroFixed then we override the type and change it to a Fixed schema
//     // if someone puts @AvroFixed on a complex type, it makes no sense, but that's their cross to bear
//     val schema = fieldAnnos.fixed.fold(baseSchema) { size =>
//       SchemaBuilder.fixed(name).doc(doc).namespace(fieldNamespace).size(size)
//     }

//     val encodedDefault = if fieldAnnos.noDefault then None else param.default.map(DefaultResolver(_, baseSchema))

//     // for a union the type that has a default must be first (including null as an explicit default)
//     // if there is no default then we'll move null to head (if present)
//     // otherwise left as is
//     val schemaWithOrderedUnion = (schema.getType, encodedDefault) match
//       case (Schema.Type.UNION, Some(defaultValue)) => SchemaHelper.moveDefaultToHead(schema, defaultValue)
//       case _ => schema

//     // the field can override the containingNamespace if the AvroNamespace annotation is present on the field
//     // we may have annotated our field with @AvroNamespace so this containingNamespace should be applied
//     // to any schemas we have generated for this field
//     val schemaWithResolvedNamespace = fieldAnnos.namespace
//       .map(SchemaHelper.overrideNamespace(schemaWithOrderedUnion, _))
//       .getOrElse(schemaWithOrderedUnion)

//     // if the field is annotated with @AvroError then the resulting schema (if a record) is set to error
//     val schemaWithResolvedError = if (fieldAnnos.error)
//       SchemaHelper.setError(schemaWithResolvedNamespace)
//     else
//       schemaWithResolvedNamespace

//     val field = new Schema.Field(name, schemaWithResolvedError, doc, encodedDefault.orNull)
//     props.foreach { case (k, v) => field.addProp(k, v: AnyRef) }
//     aliases.foreach(field.addAlias)
//     field
//   }

// //    // the name could have been overriden with @AvroName, and then must be encoded with the field mapper
// //    val name = extractor.name.getOrElse(fieldMapper.to(param.label))

// //    // if our default value is null, then we should change the type to be nullable even if we didn't use option
// //    val schemaWithPossibleNull = if (default.contains(null) && schema.getType != Schema.Type.UNION) {
// //      SchemaBuilder.unionOf().`type`(schema).and().`type`(Schema.create(Schema.Type.NULL)).endUnion()
// //    } else schema

// //    val field = encodedDefault match {
// //      case null => new Schema.Field(name, schemaWithResolvedNamespace, doc)
// //      case CustomUnionDefault(_, m) =>
// //        new Schema.Field(name, schemaWithResolvedNamespace, doc, m)
// //      case CustomEnumDefault(m) =>
// //        new Schema.Field(name, schemaWithResolvedNamespace, doc, m)
// //      case CustomUnionWithEnumDefault(_, _, m) => new Schema.Field(name, schemaWithResolvedNamespace, doc, m)
// //      case _                                   => new Schema.Field(name, schemaWithResolvedNamespace, doc, encodedDefault)
// //    }
// //
