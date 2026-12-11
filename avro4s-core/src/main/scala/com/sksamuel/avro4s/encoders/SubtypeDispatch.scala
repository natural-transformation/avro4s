package com.sksamuel.avro4s.encoders

import magnolia1.SealedTrait

/**
  * Finds the subtype of a sealed trait value without allocating.
  *
  * Magnolia's `SealedTrait.choose` allocates a `SubtypeValue` for every value, and the
  * handler passed to it is usually a closure that captures the value. Encoders call
  * this on every value, so those small objects add up.
  *
  * This helper does the same search as `choose`: it tries the subtypes in
  * `ctx.subtypes` order and picks the first one whose `isDefinedAt` accepts the value.
  * It returns the index of that subtype instead of wrapping it, so the caller can
  * read its prepared state from a plain array.
  */
private[avro4s] object SubtypeDispatch {

  type Subtype[F[_], T] = SealedTrait.Subtype[F, T, ?]

  /** The subtypes in the order `choose` tries them, as a plain array for index lookups. */
  def subtypes[F[_], T](ctx: SealedTrait[F, T]): Array[Subtype[F, T]] =
    Array.from[Subtype[F, T]](ctx.subtypes)

  /**
    * Returns the index of the first subtype that accepts the value.
    * Throws the same exception, with the same message, as `ctx.choose`.
    */
  def indexOf[F[_], T](ctx: SealedTrait[F, T], subtypes: Array[Subtype[F, T]], value: T): Int = {
    // hot code path: a plain loop, so nothing is allocated per value
    // `cast.isDefinedAt`, as in `choose`, and not the `isDefinedAt` of the subtype, which only calls that.
    // With the one call more, the JVM sometimes compiled this to code that is twice as slow.
    var i = 0
    while (i < subtypes.length) {
      if (subtypes(i).cast.isDefinedAt(value)) return i
      i += 1
    }
    throw new IllegalArgumentException(s"The given value `$value` is not a sub type of `${ctx.typeInfo}`")
  }
}
