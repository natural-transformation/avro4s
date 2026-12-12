package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.typeutils.{Annotations, Names}
import com.sksamuel.avro4s.{DirectWriter, Encoder, GenericFallbackWriter, NamedDirectWriter}
import magnolia1.SealedTrait
import org.apache.avro.Schema
import org.apache.avro.io.{Encoder => AvroEncoder}

/**
  * Writes an Option with a UNION schema. None is the union's null branch. Some writes
  * its element as the union branch the generic writer would pick for the element's
  * generic value.
  *
  * When the element writer cannot name that branch, the whole Option takes the generic
  * path. That happens for a value no branch accepts, which fails there too, for the null
  * of a pass-through encoder, and for every value of a custom [[DirectWriter]] that keeps
  * the default `writeInUnion`. Most writers never need it, so it is built on first use.
  */
private[avro4s] final class OptionDirectWriter[T](owner: Encoder[Option[T]], union: Schema, element: DirectWriter[T])
  extends DirectWriter[Option[T]] {

  // OptionEncoder requires exactly one null branch.
  private val nullIndex: Int = union.getIndexNamed("null").intValue

  // Built by a method, see GenericFallbackWriter.
  @transient private lazy val fallback = newFallback
  private def newFallback = new GenericFallbackWriter(owner, union)

  override def write(value: Option[T], out: AvroEncoder): Unit =
    // isEmpty fails on a null Option with a NullPointerException, as encode's fold does.
    if (value.isEmpty) {
      out.writeIndex(nullIndex)
      out.writeNull()
    } else if (!element.writeInUnion(value.get, union, out)) fallback.write(value, out)

  override def writeInUnion(value: Option[T], target: Schema, out: AvroEncoder): Boolean =
    if (value.isEmpty) DirectWriter.writeBranch("null", target, out)(out.writeNull())
    else element.writeInUnion(value.get, target, out)
}

/**
  * Writes an Either with a UNION schema: the branch of the Left or Right value. It takes
  * the generic fallback for the same values as [[OptionDirectWriter]].
  */
private[avro4s] final class EitherDirectWriter[A, B](owner: Encoder[Either[A, B]], union: Schema,
                                                     left: DirectWriter[A], right: DirectWriter[B])
  extends DirectWriter[Either[A, B]] {

  // Built by a method, see GenericFallbackWriter.
  @transient private lazy val fallback = newFallback
  private def newFallback = new GenericFallbackWriter(owner, union)

  override def write(value: Either[A, B], out: AvroEncoder): Unit =
    if (!writeInUnion(value, union, out)) fallback.write(value, out)

  // The same match as encode, so a null Either fails with the same MatchError.
  override def writeInUnion(value: Either[A, B], target: Schema, out: AvroEncoder): Boolean = value match {
    case Left(l) => left.writeInUnion(l, target, out)
    case Right(r) => right.writeInUnion(r, target, out)
  }
}

private[avro4s] object UnionDirectWriters {

  /**
    * Prepares a sealed trait of case classes with a UNION schema. This is the walk of
    * `TypeUnions.encoder`: the subtypes in `SubtypeOrdering` order, each prepared once
    * with the union branch of its full name. So preparation errors are encode's errors.
    */
  def typeUnion[T](ctx: SealedTrait[Encoder, T], owner: Encoder[T], schema: Schema): DirectWriter[T] = {
    require(schema.isUnion)
    // The subtypes in the order `choose` tries them, and their writers at the same index.
    val subtypes = SubtypeDispatch.subtypes(ctx)
    val writers = new Array[DirectWriter[Any]](subtypes.length)
    // The positions in SubtypeOrdering order, without its per-comparison allocations.
    val order = DirectPreparation.unionOrder(ctx)
    var i = 0
    while (i < order.positions.length) {
      val position = order.positions(i)
      val st = subtypes(position)
      // The name of the branch, as encode computes it from the subtype's own and inherited
      // annotations. Without inherited annotations it is the name the sort already built:
      // Annotations(own, Nil) gives the same name and namespace as Annotations(own).
      val fullName =
        if (st.inheritedAnnotations.isEmpty) order.fullNames(position)
        else Names(st.typeInfo, new Annotations(st.annotations, st.inheritedAnnotations)).fullName
      val subschema: Schema = SchemaHelper.extractTraitSubschema(fullName, schema)
      writers(position) = st.typeclass.asInstanceOf[Encoder[Any]].directWriter(subschema)
      i += 1
    }
    new TypeUnionDirectWriter(ctx, subtypes, owner, schema, writers)
  }

  /**
    * Prepares a sealed trait of objects with an ENUM schema. This is the walk of
    * `SealedTraits.encoder`: the subtypes in enum order take the schema's symbols in
    * order. The generic writer writes the ordinal of the symbol, computed here once.
    */
  def enumeration[T](ctx: SealedTrait[Encoder, T], schema: Schema): DirectWriter[T] = {
    val subtypes = SubtypeDispatch.subtypes(ctx)
    val ordinals = new Array[Int](subtypes.length)
    // The positions in the order of sortBy(_.index).sorted(EnumOrdering); the i-th takes symbol i.
    val order = DirectPreparation.enumOrder(ctx)
    var i = 0
    while (i < order.length) {
      ordinals(order(i)) = schema.getEnumOrdinal(schema.getEnumSymbols.get(i))
      i += 1
    }
    new EnumDirectWriter(ctx, subtypes, schema.getFullName, ordinals)
  }
}

/**
  * Writes a sealed trait value as the union branch of its subtype. The subtype is found
  * with [[SubtypeDispatch]], like the generic path, so a value of no subtype fails with
  * the same exception. It takes the generic fallback when the union has no branch for the
  * subtype, where the generic writer fails too, and for a subtype with a custom
  * [[DirectWriter]] that keeps the default `writeInUnion`. So it is built on first use.
  */
private[avro4s] final class TypeUnionDirectWriter[T](ctx: SealedTrait[Encoder, T],
                                                     subtypes: Array[SubtypeDispatch.Subtype[Encoder, T]],
                                                     owner: Encoder[T], union: Schema,
                                                     writers: Array[DirectWriter[Any]]) extends DirectWriter[T] {

  // Built by a method, see GenericFallbackWriter.
  @transient private lazy val fallback = newFallback
  private def newFallback = new GenericFallbackWriter(owner, union)

  override def write(value: T, out: AvroEncoder): Unit =
    if (!writeInUnion(value, union, out)) fallback.write(value, out)

  override def writeInUnion(value: T, target: Schema, out: AvroEncoder): Boolean = {
    val i = SubtypeDispatch.indexOf(ctx, subtypes, value)
    writers(i).writeInUnion(subtypes(i).cast(value), target, out)
  }
}

/** Writes a sealed trait object as the ordinal of its enum symbol. The generic value is an EnumSymbol. */
private[avro4s] final class EnumDirectWriter[T](ctx: SealedTrait[Encoder, T],
                                                subtypes: Array[SubtypeDispatch.Subtype[Encoder, T]],
                                                fullName: String, ordinals: Array[Int])
  extends NamedDirectWriter[T](fullName) {

  override def write(value: T, out: AvroEncoder): Unit =
    out.writeEnum(ordinals(SubtypeDispatch.enumIndexOf(ctx, subtypes, value)))
}
