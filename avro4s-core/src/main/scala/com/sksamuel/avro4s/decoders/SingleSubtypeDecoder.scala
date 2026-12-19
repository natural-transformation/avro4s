package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.typeutils.SingleSubtype
import com.sksamuel.avro4s.{Decoder, DirectReader, GenericValueReader}
import magnolia1.SealedTrait
import org.apache.avro.Schema
import org.apache.avro.io.{Decoder => AvroDecoder}

private[avro4s] object SingleSubtypeDecoder {

  /** The decoder of a sealed trait with just this subtype: the subtype's own, wrapped when it is the built-in one. */
  def apply[T](ctx: SealedTrait[Decoder, T], subtype: SealedTrait.Subtype[Decoder, T, ?]): Decoder[T] = {
    val decoder = subtype.typeclass.asInstanceOf[Decoder[T]]
    if (!SingleSubtype.hasRecordCodec(ctx, subtype, classOf[RecordDecoder[?]])) decoder
    else new SingleSubtypeDecoder(decoder.asInstanceOf[RecordDecoder[T]], SingleSubtype.recordName(subtype))
  }
}

/**
  * The derived decoder of a sealed trait with one record subtype. It is the decoder of that
  * record, and it also accepts a union of just that record. See [[SingleSubtype]].
  *
  * `decodeRaw` is inherited on purpose: it has to call the `decode` of this class. The other
  * members that a decoder can override have the same values here as in a [[RecordDecoder]].
  *
  * @param record     the built-in decoder of the subtype
  * @param recordName the full Avro name of its record
  */
private[avro4s] final class SingleSubtypeDecoder[T](record: RecordDecoder[T], recordName: String) extends Decoder[T] {

  // Avro's generic reader has already read the index, so the value is the record.
  override def decode(schema: Schema): Any => T = record.decode(SingleSubtype.branchOf(schema, recordName))

  override def directReader(schema: Schema): DirectReader[T] = {
    val branch = SingleSubtype.branchOf(schema, recordName)
    val reader = record.directReader(branch)
    if (branch eq schema) reader else new SingleBranchDirectReader(reader)
  }

  /** A projection of the bare record. It takes the schemas as they are, so a union never has one. */
  private[avro4s] def projectedReader(writer: Schema, reader: Schema): DirectReader[T] =
    record.projectedReader(writer, reader)
}

/**
  * Reads the index of the only branch and then its record. A wrong index and the end of the input are
  * errors of the Avro decoder, so they are not guarded: no Scala default may hide them.
  */
private final class SingleBranchDirectReader[T](branch: DirectReader[T]) extends DirectReader[T] {
  override def read(in: AvroDecoder): T = {
    GenericValueReader.unionIndex(in, 1)
    branch.read(in)
  }
}
