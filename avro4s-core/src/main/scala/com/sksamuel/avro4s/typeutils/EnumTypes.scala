package com.sksamuel.avro4s.typeutils

import magnolia1.SealedTrait

object EnumOrdering extends Ordering[SealedTrait.Subtype[_, _, _]] {
  override def compare(a: SealedTrait.Subtype[_, _, _], b: SealedTrait.Subtype[_, _, _]): Int = {

    val annosA = Annotations(a.annotations)
    val annosB = Annotations(b.annotations)

    // No getOrElse: its by-name default allocates a closure on every comparison.
    val priorityA = annosA.sortPriority match { case Some(p) => p; case None => 0F }
    val priorityB = annosB.sortPriority match { case Some(p) => p; case None => 0F }

    if (priorityA == priorityB) 0 else priorityB.compare(priorityA)
  }
}