package com.sksamuel.avro4s

import com.sksamuel.avro4s.decoders.{RecordDecoder, SingleSubtypeDecoder}
import org.apache.avro.{Schema, SystemLimitException}
import org.apache.avro.generic.GenericData
import org.apache.avro.io.{DatumReader, Decoder => AvroDecoder}

/**
  * How the input streams use [[DirectReader]]s.
  *
  * A stream reads directly when the writer schema equals the reader schema.
  * Then no schema resolution is needed and the binary layout is the reader's.
  * A derived record can also read a simple projection of unchanged built-in leaf fields.
  * Every other schema change keeps the generic resolver (reordering, aliases, defaults,
  * promotions, enum and union resolution).
  *
  * Direct readers reproduce what Avro's generic "fast reader" builds. That reader is
  * on by default in Avro 1.12. When it is switched off (`org.apache.avro.fastread=false`),
  * streams keep the generic path too.
  *
  * Each stream asks its decoder for a reader exactly when it prepared its decode function
  * before. The built-in decoders prepare a new reader for every stream. A [[PreparedDecoder]]
  * lets a serde reuse a reader for successive messages. Overlapping calls prepare separately.
  */
private[avro4s] object DirectStreamReading {

  /** True when data written with `writerSchema` can be read directly with `readerSchema`. */
  def applies(writerSchema: Schema, readerSchema: Schema): Boolean =
    GenericData.get.isFastReaderEnabled && ((writerSchema eq readerSchema) || writerSchema == readerSchema)

  /** Prepares an equal-schema reader or a proven record projection; null keeps generic resolution. */
  def prepare[T](decoder: Decoder[T], writer: Schema, reader: Schema): DirectReader[T] =
    if (!GenericData.get.isFastReaderEnabled) null
    else if ((writer eq reader) || writer == reader) decoder.directReader(reader)
    else decoder match {
      case record: RecordDecoder[?] => record.projectedReader(writer, reader).asInstanceOf[DirectReader[T]]
      case single: SingleSubtypeDecoder[?] => single.projectedReader(writer, reader).asInstanceOf[DirectReader[T]]
      case _ => null
    }

  /**
    * Reads one top-level datum. A deferred conversion failure is unwrapped here, after
    * the datum is consumed, so the caller sees the original exception.
    * The allocation scope matches the one of Avro's `GenericDatumReader.read`.
    */
  def read[T](reader: DirectReader[T], in: AvroDecoder): T = {
    SystemLimitException.beginCollectionAllocationScope()
    try reader.read(in)
    catch { case e: DirectDecodingFailure => throw e.getCause }
    finally SystemLimitException.endCollectionAllocationScope()
  }
}

/**
  * A DatumReader for `DataFileStream` that reads T directly when the file's schema
  * equals the reader schema or admits a proven projection, and delegates otherwise.
  *
  * `DataFileStream.next` counts a datum only when `read` returns. So a conversion
  * failure is returned as a [[DirectDataFailure]] value instead of thrown, and the
  * stream throws its cause right after `next`, where the generic path throws too.
  *
  * Preparation follows the stream's rules for a decode function:
  *  - With given schemas, the stream calls [[prepareGiven]] once, right after the
  *    header is read.
  *  - Without given schemas, the reader is prepared at the first record. A failed
  *    preparation is not kept: that record is consumed generically, the failure is
  *    reported for it, and the next record prepares again.
  *
  * A stream is used by one thread, so the mutable fields need no synchronisation.
  *
  * @param readerSchema the caller's reader schema, or None to read with the file's schema
  */
private[avro4s] final class DirectDataFileReader[T](generic: DatumReader[Any],
                                                    readerSchema: Option[Schema],
                                                    decoder: Decoder[T]) extends DatumReader[Any] {
  // Header-only streams defer preparation until the first read, which can run
  // inside a different caller's strict scope. Use the policy from stream construction.
  private val policy = if (readerSchema.isEmpty) StrictDecoding.current else DecodingPolicy.Compatible

  def prepareWriterDecoder(): Any => T =
    StrictDecoding.withPolicy(policy)(decoder.decode(writerSchema))

  // The file's schema. Set by DataFileStream's constructor, before any read.
  private var writerSchema: Schema = null
  // The prepared reader, or null for the generic path.
  private var direct: DirectReader[T] = null

  def isDirect: Boolean = direct != null

  override def setSchema(schema: Schema): Unit = {
    generic.setSchema(schema)
    writerSchema = schema
  }

  /**
    * With given schemas: prepares the direct reader when the file's schema equals the
    * reader schema, or is a proven projection. Returns false for generic resolution.
    * A preparation failure is thrown to the caller, like that of a decode function.
    */
  def prepareGiven(): Boolean = readerSchema match {
    case Some(schema) =>
      direct = DirectStreamReading.prepare(decoder, writerSchema, schema)
      direct != null
    case _ => false
  }

  // Only conversion failures are returned as values: their datum is consumed.
  // Decoder failures (end of input, corrupt data) are thrown, as by the generic reader.
  override def read(reuse: Any, in: AvroDecoder): Any =
    if (direct != null) readDirect(in)
    else if (readerSchema.isEmpty && DirectStreamReading.applies(writerSchema, writerSchema)) {
      // Without given schemas: prepare at the first record.
      try direct = StrictDecoding.withPolicy(policy)(decoder.directReader(writerSchema))
      catch {
        // Every error, also a fatal one: a record that stays unread would be tried again for ever.
        case e: Throwable =>
          // Consume this record, report the failure for it, and keep nothing.
          generic.read(reuse, in)
          return new DirectDataFailure(e)
      }
      readDirect(in)
    } else generic.read(reuse, in)

  private def readDirect(in: AvroDecoder): Any = {
    SystemLimitException.beginCollectionAllocationScope()
    try direct.read(in)
    catch { case e: DirectDecodingFailure => new DirectDataFailure(e.getCause) }
    finally SystemLimitException.endCollectionAllocationScope()
  }

  /** Turns what `read` returned into T, or throws the conversion failure. */
  def value(datum: Any): T = datum match {
    case failure: DirectDataFailure => throw failure.cause
    case value => value.asInstanceOf[T]
  }
}

/** A conversion failure of a fully read datum. See [[DirectDataFileReader]]. */
private[avro4s] final class DirectDataFailure(val cause: Throwable)
