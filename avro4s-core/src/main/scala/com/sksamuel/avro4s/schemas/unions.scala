package com.sksamuel.avro4s.schemas

import com.sksamuel.avro4s.SchemaFor
import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.typeutils.{Names, SubtypeOrdering, UnionBranches}
import magnolia1.SealedTrait
import org.apache.avro.Schema
import scala.jdk.CollectionConverters.*

object TypeUnions {

  private[schemas] def branch[T](ctx: SealedTrait[SchemaFor, T], st: SealedTrait.Subtype[SchemaFor, T, ?]): Schema = {
    val source = st.typeclass.schema
    if (ctx.isEnum && source.getType == Schema.Type.RECORD && source.getFields.isEmpty) {
      val ns = Names.sanitizeNamespace(UnionBranches.enumNamespace(ctx, st))
      if (ns == source.getNamespace) source else SchemaHelper.overrideNamespace(source, ns)
    } else source
  }

  //  def decoder[T](ctx: SealedTrait[Decoder, T],
  //                 env: DefinitionEnvironment[Decoder],
  //                 update: SchemaUpdate): Decoder[T] = {
  //    // cannot extend the recursive environment with an initial type union decoder with empty union schema, as Avro Schema
  //    // doesn't support this. So we use the original recursive environment to build subtypes, meaning that in case of a
  //    // recursive schema, two identical type union decoders may be created instead of one.
  //    val subtypeDecoders = enrichedSubtypes(ctx, update).map { case (st, u) => new UnionDecoder[T](st)(env, u) }
  //    val schemaFor = buildSchema[T](update, subtypeDecoders.map(_.schema))
  //    val decoderByName = subtypeDecoders.map(decoder => decoder.fullName -> decoder).toMap
  //    new TypeUnionDecoder[T](ctx, schemaFor, decoderByName)
  //  }

  def schema[T](ctx: SealedTrait[SchemaFor, T]): SchemaFor[T] = {
    // (An unused Seq of two SchemaBuilder-made schemas was removed here. Each
    // SchemaBuilder.builder() creates a name context with all primitive schemas.)
    val sortedSubtypes = ctx.subtypes.sorted(SubtypeOrdering)
    val branches = sortedSubtypes.map(st => branch(ctx, st))
    new SchemaFor[T] {
      override val schema: Schema = SchemaHelper.createSafeUnion(branches: _*)

      // Keep the derived schema without serializing subtype dispatch or converters.
      private def writeReplace(): AnyRef = SchemaFor[T](schema)

      // An explicit map(overrideNamespace) can move the entire derived
      // union. Only match the transformed names while building a default,
      // where the Scala value has already selected the original subtype.
      // Runtime union codecs still require the exact full name.
      private def defaultBranch(source: Schema, target: Schema): Schema = {
        val name = source.getFullName
        if (target.isUnion && target.getIndexNamed(name) == null && target.getTypes.size == branches.length) {
          val moved = target.getTypes.asScala
          val names = branches.iterator.map(_.getName).toSet
          if (names.size == branches.length && branches.forall(_.getType == Schema.Type.RECORD) &&
              moved.forall(s => s.getType == Schema.Type.RECORD && s.getNamespace == moved.head.getNamespace &&
                names.contains(s.getName)))
            return moved.find(_.getName == source.getName).get
        }
        SchemaHelper.extractTraitSubschema(name, target)
      }

      override private[avro4s] def resolveDefault(value: T, target: Schema): AnyRef = {
        val index = sortedSubtypes.indexWhere(_.cast.isDefinedAt(value))
        if (index < 0) throw new org.apache.avro.AvroTypeException("No record branch matches the default")
        val st = sortedSubtypes(index)
        val child = defaultBranch(branches(index), target)
        st.typeclass.nestedDefault(st.cast(value), child)
      }
    }
  }

  //
  //  private def enrichedSubtypes[Typeclass[_], T](ctx: SealedTrait[Typeclass, T],
  //                                                update: SchemaUpdate): Seq[(Subtype[Typeclass, T], SchemaUpdate)] = {
  //    val enrichedUpdate = update match {
  //      case NoUpdate =>
  //        // in case of namespace annotations, pass the namespace update down to all subtypes
  //        val ns = new AnnotationExtractors(ctx.annotations).namespace
  //        ns.fold[SchemaUpdate](NoUpdate)(NamespaceUpdate)
  //      case _ => update
  //    }
  //
  //    def subtypeSchemaUpdate(st: Subtype[Typeclass, T]) = enrichedUpdate match {
  //      case FullSchemaUpdate(schemaFor) =>
  //        val schema = schemaFor.schema
  //        val fieldMapper = schemaFor.fieldMapper
  //        val nameExtractor = NameExtractor(st.typeName, st.annotations ++ ctx.annotations)
  //        val subtypeSchema = SchemaFor(SchemaHelper.extractTraitSubschema(nameExtractor.fullName, schema), fieldMapper)
  //        FullSchemaUpdate(subtypeSchema)
  //      case _ => enrichedUpdate
  //    }
  //
  //    def priority(st: Subtype[Typeclass, T]) = new AnnotationExtractors(st.annotations).sortPriority.getOrElse(0.0f)
  //    val sortedSubtypes = ctx.subtypes.sortWith((l, r) => priority(l) > priority(r))
  //
  //    sortedSubtypes.map(st => (st, subtypeSchemaUpdate(st)))
  //  }
  //
  //  private[avro4s] def validateNewSchema[T](schemaFor: SchemaFor[T]) = {
  //    val newSchema = schemaFor.schema
  //    if (newSchema.getType != Schema.Type.UNION)
  //      throw new Avro4sConfigurationException(s"Schema type for record codecs must be UNION, received $newSchema")
  //  }
}
