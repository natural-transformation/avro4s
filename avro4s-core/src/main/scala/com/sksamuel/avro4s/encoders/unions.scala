package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.typeutils.SubtypeOrdering
import com.sksamuel.avro4s.typeutils.{Annotations, Names}
import com.sksamuel.avro4s.{DirectWriter, Encoder, SchemaFor}
import magnolia1.SealedTrait
import org.apache.avro.Schema

object TypeUnions {

  /**
    * Builds an [[Encoder]] for a sealed trait enum.
    */
  def encoder[T](ctx: SealedTrait[Encoder, T]): Encoder[T] = new Encoder[T] {
    override private[avro4s] def isUnionEncoder: Boolean = true

    override def encode(schema: Schema): T => AnyRef = {
      require(schema.isUnion)

      val encoderBySubtype = ctx.subtypes.sorted(SubtypeOrdering).map(st => {

        val annos: Annotations = new Annotations(st.annotations, st.inheritedAnnotations)
        val names = Names(st.typeInfo, annos)

        val subschema: Schema = SchemaHelper.extractTraitSubschema(names.fullName, schema)
        val encodeT: T => Any = st.typeclass.asInstanceOf[Encoder[T]].encode(subschema)

        (st, encodeT)
      }).toMap

      // Subtypes and their prepared encoders, in the order Magnolia's `choose` tries them.
      // SubtypeDispatch walks these arrays per value. Unlike `ctx.choose` it allocates
      // no SubtypeValue and no capturing closure for each encoded value.
      val subtypes = SubtypeDispatch.subtypes(ctx)
      val encoders: Array[T => Any] = subtypes.map(st => encoderBySubtype(st))

      { value =>
        val i = SubtypeDispatch.indexOf(ctx, subtypes, value)
        // No `subtypes(i).cast(value)`: the subtype has accepted the value, so that only costs a call.
        encoders(i).apply(value).asInstanceOf[AnyRef]
      }
    }

    override def directWriter(schema: Schema): DirectWriter[T] = UnionDirectWriters.typeUnion(ctx, this, schema)
  }
}
