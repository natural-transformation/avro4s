package com.sksamuel.avro4s.typeutils

import magnolia1.SealedTrait
import org.apache.avro.Schema

/**
  * The rules that the encoder and the decoder of a sealed trait with one subtype share.
  *
  * Such a trait is derived as the bare record of its subtype. Version 5.1.0 derived a union of
  * just that record. A caller can still supply that union, and then Avro reads and writes the
  * branch index. See docs/codec-migration.md.
  */
private[avro4s] object SingleSubtype {

  /**
    * True when the subtype has the built-in record codec itself. Only that one can take a
    * one-branch union. A user's codec, and a subclass, a mapped or a strict version of the
    * built-in one, keeps the schemas it always saw. Enums and objects never had this layout.
    *
    * The codec is null when a user's object reads it before it initialises it. That must not
    * fail here: it would break the whole object, also when nothing uses the codec.
    *
    * @param recordCodec the class of the built-in record codec
    */
  def hasRecordCodec[F[_], T](ctx: SealedTrait[F, T], subtype: SealedTrait.Subtype[F, T, ?], recordCodec: Class[?]): Boolean = {
    val codec: Any = subtype.typeclass
    !ctx.isEnum && !subtype.isObject && codec != null && (codec.getClass eq recordCodec)
  }

  /** The full name that `Records.schema` gives the record of this subtype. */
  def recordName(subtype: SealedTrait.Subtype[?, ?, ?]): String = {
    val names = Names(subtype.typeInfo, Annotations(subtype.annotations, subtype.inheritedAnnotations))
    val namespace = Names.sanitizeNamespace(names.namespace)
    val name = Names.sanitizeName(names.name)
    if (namespace.isEmpty) name else namespace + "." + name
  }

  /**
    * The record `fullName` when `schema` is a union of just that record. Any other schema is
    * returned as it is, also null, so the record codec accepts or rejects it as before.
    */
  def branchOf(schema: Schema, fullName: String): Schema =
    if (schema == null || !schema.isUnion || schema.getTypes.size != 1) schema
    else {
      val branch = schema.getTypes.get(0)
      if (branch.getType == Schema.Type.RECORD && branch.getFullName == fullName) branch else schema
    }
}
