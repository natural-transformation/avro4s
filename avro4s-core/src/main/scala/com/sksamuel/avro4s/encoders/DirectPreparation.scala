package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.typeutils.{Annotations, Names}
import magnolia1.SealedTrait
import org.apache.avro.Schema

import scala.jdk.CollectionConverters.*

/**
  * Cheaper twins of preparation steps of the generic encoders. A stream prepares its
  * direct writer once per stream, and many applications build a stream per message, so
  * these steps run often. Each gives exactly the generic step's result and errors;
  * `DirectEncodePreparationTest` compares them.
  */
private[avro4s] object DirectPreparation {

  /**
    * The checks and the element schema of `OptionEncoder.encode`, in the same order and
    * with the same messages. It walks the union once instead of converting it to a Scala
    * list and partitioning it, so a two-branch union allocates nothing.
    */
  def optionElementSchema(schema: Schema): Schema = {
    if (schema.getType != Schema.Type.UNION)
      throw new IllegalArgumentException("requirement failed: Options can only be encoded with a UNION schema")
    val types = schema.getTypes
    if (types.size() < 2)
      throw new IllegalArgumentException("requirement failed: Options can only be encoded with a union schema with 2 or more types")
    var nulls = 0
    var i = 0
    while (i < types.size) {
      if (types.get(i).getType == Schema.Type.NULL) nulls += 1
      i += 1
    }
    if (nulls != 1)
      throw new IllegalArgumentException(s"requirement failed: exactly one of the schemas must be null (found $nulls)")
    // One null branch and one other: that other branch. Else a union of the others, in order.
    if (types.size == 2) types.get(if (types.get(0).getType == Schema.Type.NULL) 1 else 0)
    else Schema.createUnion(types.asScala.filter(_.getType != Schema.Type.NULL).asJava)
  }

  /**
    * The subtypes of a union in the order of `ctx.subtypes.sorted(SubtypeOrdering)`.
    *
    * @param positions the positions in `ctx.subtypes`, in that order.
    * @param fullNames the full name SubtypeOrdering compares, by position in `ctx.subtypes`.
    */
  final class UnionOrder(val positions: Array[Int], val fullNames: Array[String])

  /**
    * SubtypeOrdering builds two Annotations and two Names for every comparison. Here the
    * sort keys (priority and full name) are built once per subtype, and the positions are
    * sorted with the same comparison, by the same stable JDK sort, so the order is the same.
    */
  def unionOrder[F[_], T](ctx: SealedTrait[F, T]): UnionOrder = {
    val subtypes = ctx.subtypes
    val priorities = new Array[Float](subtypes.length)
    val fullNames = new Array[String](subtypes.length)
    var i = 0
    while (i < subtypes.length) {
      val annos = new Annotations(subtypes(i).annotations)
      priorities(i) = annos.sortPriority match { case Some(p) => p; case None => 999999F }
      fullNames(i) = new Names(subtypes(i).typeInfo, annos).fullName
      i += 1
    }
    val positions = sortPositions(subtypes.length) { (a, b) =>
      if (priorities(a) == priorities(b)) fullNames(a).compare(fullNames(b)) else priorities(b).compare(priorities(a))
    }
    new UnionOrder(positions, fullNames)
  }

  /**
    * The positions in `ctx.subtypes`, in the order of
    * `ctx.subtypes.sortBy(_.index).sorted(EnumOrdering)`: by index, then by descending
    * priority with ties kept in index order. The priorities are read once per subtype.
    */
  def enumOrder[F[_], T](ctx: SealedTrait[F, T]): Array[Int] = {
    val subtypes = ctx.subtypes
    val priorities = new Array[Float](subtypes.length)
    var i = 0
    while (i < subtypes.length) {
      priorities(i) = new Annotations(subtypes(i).annotations).sortPriority match { case Some(p) => p; case None => 0F }
      i += 1
    }
    val byIndex = sortPositions(subtypes.length)((a, b) => Integer.compare(subtypes(a).index, subtypes(b).index))
    val order = sortPositions(subtypes.length) { (a, b) =>
      val pa = priorities(byIndex(a))
      val pb = priorities(byIndex(b))
      if (pa == pb) 0 else pb.compare(pa)
    }
    order.map(byIndex)
  }

  /** The positions 0 until n, stably sorted by `compare` (java.util.Arrays.sort on objects is stable). */
  private def sortPositions(n: Int)(compare: (Int, Int) => Int): Array[Int] = {
    // Integers below 128 are cached, so boxing the positions allocates nothing.
    val positions = Array.tabulate[Integer](n)(Integer.valueOf)
    java.util.Arrays.sort(positions, (a: Integer, b: Integer) => compare(a.intValue, b.intValue))
    positions.map(_.intValue)
  }
}
