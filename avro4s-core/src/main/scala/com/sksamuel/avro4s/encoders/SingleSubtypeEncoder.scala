package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.typeutils.SingleSubtype
import com.sksamuel.avro4s.{DirectWriter, Encoder, GenericFallbackWriter}
import magnolia1.SealedTrait
import org.apache.avro.Schema
import org.apache.avro.io.{Encoder => AvroEncoder}

private[avro4s] object SingleSubtypeEncoder {

  /** The encoder of a sealed trait with just this subtype: the subtype's own, wrapped when it is the built-in one. */
  def apply[T](ctx: SealedTrait[Encoder, T], subtype: SealedTrait.Subtype[Encoder, T, ?]): Encoder[T] = {
    val encoder = subtype.typeclass.asInstanceOf[Encoder[T]]
    if (!SingleSubtype.hasRecordCodec(ctx, subtype, classOf[RecordEncoder[?]])) encoder
    else new SingleSubtypeEncoder(encoder, SingleSubtype.recordName(subtype))
  }
}

/**
  * The derived encoder of a sealed trait with one record subtype. It is the encoder of that
  * record, and it also accepts a union of just that record. See [[SingleSubtype]].
  *
  * @param record     the built-in encoder of the subtype
  * @param recordName the full Avro name of its record
  */
private[avro4s] final class SingleSubtypeEncoder[T](record: Encoder[T], recordName: String) extends Encoder[T] {

  // Avro's generic writer writes the index: it finds the branch by the name of the record.
  override def encode(schema: Schema): T => AnyRef = record.encode(SingleSubtype.branchOf(schema, recordName))

  override def directWriter(schema: Schema): DirectWriter[T] = {
    val branch = SingleSubtype.branchOf(schema, recordName)
    val writer = record.directWriter(branch)
    if (branch eq schema) writer else new SingleBranchDirectWriter(this, schema, writer)
  }
}

/** Writes the index of the only branch and then its record. */
private final class SingleBranchDirectWriter[T](owner: Encoder[T], union: Schema, branch: DirectWriter[T])
  extends DirectWriter[T] {

  // Built by a method, see GenericFallbackWriter. The writer of a derived record always finds its
  // branch, so this is only for the contract of writeInUnion.
  @transient private lazy val fallback = newFallback
  private def newFallback = new GenericFallbackWriter(owner, union)

  override def write(value: T, out: AvroEncoder): Unit =
    if (!branch.writeInUnion(value, union, out)) fallback.write(value, out)

  // A union in a union does not exist: `target` is the union around this one, with its branch in it.
  override def writeInUnion(value: T, target: Schema, out: AvroEncoder): Boolean =
    branch.writeInUnion(value, target, out)
}
