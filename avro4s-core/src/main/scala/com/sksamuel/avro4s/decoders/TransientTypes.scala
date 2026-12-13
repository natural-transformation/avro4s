package com.sksamuel.avro4s.decoders

import scala.quoted.*

object TransientTypes {
  private[avro4s] inline def flags[T]: String = ${ flagsImpl[T] }

  // Magnolia indexes parameters in case-field order. Emit one constant
  // per product, so neither reader needs to inspect an erased accessor
  // or evaluate a transient parameter's lazy decoder to recognize None.
  private def flagsImpl[T: Type](using Quotes): Expr[String] = {
    import quotes.reflect.*
    val product = TypeRepr.of[T].dealias
    val none = TypeRepr.of[None.type]
    Expr(product.typeSymbol.caseFields.map { field =>
      val declared = product.memberType(field).dealias
      if (none <:< declared) '1'
      else if (declared.typeSymbol.flags.is(Flags.Param)) '?'
      else '0'
    }.mkString)
  }
}
