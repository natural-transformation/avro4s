package com.sksamuel.avro4s.typeutils

import magnolia1.SealedTrait

/** Names shared by schema derivation, default conversion and the generic and direct union codecs. */
private[avro4s] object UnionBranches {
  // Magnolia may report the enclosing package as the owner of a Scala
  // enum singleton. Its siblings with parameters have the enum as owner.
  def enumNamespace[F[_], T](ctx: SealedTrait[F, T], st: SealedTrait.Subtype[F, T, ?]): String =
    Annotations(st.annotations, st.inheritedAnnotations).namespace.getOrElse {
      // Generic case records carry the arguments in their own names.
      // Their namespace is the enclosing enum's declaration, e.g. Opt.Full__Int.
      val owner = Names(ctx.typeInfo).namespace
      if (owner.isEmpty) ctx.typeInfo.short else owner + "." + ctx.typeInfo.short
    }

  def fullName[F[_], T](ctx: SealedTrait[F, T], st: SealedTrait.Subtype[F, T, ?]): String = {
    val names = Names(st.typeInfo, Annotations(st.annotations, st.inheritedAnnotations))
    if (!ctx.isEnum) names.fullName
    else {
      val ns = Names.sanitizeNamespace(enumNamespace(ctx, st))
      val name = Names.sanitizeName(names.name)
      if (ns.isEmpty) name else ns + "." + name
    }
  }
}
