package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.avroutils.IsoOffsetDateTime
import com.sksamuel.avro4s.schemas.{NanosOfTheDayLogicalType, TimestampNanosLogicalType}
import com.sksamuel.avro4s.{Avro4sConfigurationException, DirectWriter, Encoder, GenericFallbackWriter, SchemaFor}
import org.apache.avro.LogicalTypes.{TimeMicros, TimeMillis, TimestampMicros, TimestampMillis}
import org.apache.avro.Schema

import java.sql.Timestamp
import java.time.{Instant, LocalDate, LocalDateTime, LocalTime, OffsetDateTime, ZoneOffset}
import java.sql.Date

trait TemporalEncoders:
  given Encoder[Instant] = InstantEncoder
  given TimestampEncoder: Encoder[Timestamp] = InstantEncoder.contramap[Timestamp](_.toInstant)

  // A contramap over IntEncoder encodes the same days. But its mapping function returns the
  // day in a box, 16 bytes per date, also when a stream writes it. IntValueEncoder boxes
  // the day for a generic value only, and a stream writes it unboxed.
  given LocalDateEncoder: Encoder[LocalDate] = new IntValueEncoder[LocalDate](value => value.toEpochDay.toInt)
  given Encoder[LocalTime] = LocalTimeEncoder
  given Encoder[LocalDateTime] = LocalDateTimeEncoder

  given DateEncoder: Encoder[Date] = new IntValueEncoder[Date](value => value.toLocalDate.toEpochDay.toInt)
  given Encoder[OffsetDateTime] = OffsetDateTimeEncoder

object OffsetDateTimeEncoder extends Encoder[OffsetDateTime] :
  // Same String as value.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME).
  // Years 0 to 9999 are written directly; see IsoOffsetDateTime.
  override def encode(schema: Schema): OffsetDateTime => AnyRef = { value =>
    IsoOffsetDateTime.format(value)
  }

  // The generic value is a java.lang.String whatever the schema. Only STRING can write it.
  override def directWriter(schema: Schema): DirectWriter[OffsetDateTime] =
    if (schema.getType == Schema.Type.STRING) new EncodedStringDirectWriter(encode(schema))
    else new GenericFallbackWriter(this, schema)

object LocalTimeEncoder extends Encoder[LocalTime] :
  override def encode(schema: Schema): LocalTime => AnyRef = {
    val toNanosFactor = schema.getLogicalType match {
      case _: TimeMicros => 1000L
      case _: TimeMillis => 1000000L
      case NanosOfTheDayLogicalType => 1L
      case _ => throw new Avro4sConfigurationException(s"Unsupported logical type for LocalTime: ${schema}")
    }
    { value => java.lang.Long.valueOf(value.toNanoOfDay / toNanosFactor) }
  }

  override def directWriter(schema: Schema): DirectWriter[LocalTime] = {
    // encode validates the logical type with the generic path's error.
    encode(schema)
    if (!NumberDirectWriter.isNumeric(schema)) new GenericFallbackWriter(this, schema)
    else {
      val toNanosFactor = schema.getLogicalType match {
        case _: TimeMicros => 1000L
        case _: TimeMillis => 1000000L
        case _ => 1L
      }
      new LongValueDirectWriter[LocalTime](schema.getType) {
        def toLong(value: LocalTime): Long = value.toNanoOfDay / toNanosFactor
      }
    }
  }

object LocalDateTimeEncoder extends TemporalWithLogicalTypeEncoder[LocalDateTime] :
  def epochMillis(temporal: LocalDateTime): Long = temporal.toInstant(ZoneOffset.UTC).toEpochMilli
  def epochSeconds(temporal: LocalDateTime): Long = temporal.toEpochSecond(ZoneOffset.UTC)
  def nanos(temporal: LocalDateTime): Long = temporal.getNano.toLong

object InstantEncoder extends TemporalWithLogicalTypeEncoder[Instant] :
  def epochMillis(temporal: Instant): Long = temporal.toEpochMilli
  def epochSeconds(temporal: Instant): Long = temporal.getEpochSecond
  def nanos(temporal: Instant): Long = temporal.getNano.toLong

private abstract class TemporalWithLogicalTypeEncoder[T] extends Encoder[T] :

  def epochMillis(temporal: T): Long
  def epochSeconds(temporal: T): Long
  def nanos(temporal: T): Long

  override def encode(schema: Schema): T => AnyRef = {
    val toLong: T => Long = schema.getLogicalType match {
      case _: TimestampMillis => epochMillis
      case _: TimestampMicros => t => epochSeconds(t) * 1000000L + nanos(t) / 1000L
      case TimestampNanosLogicalType => t => epochSeconds(t) * 1000000000L + nanos(t)
      case _ => throw new Avro4sConfigurationException(s"Unsupported logical type for temporal: ${schema}")
    }
    { value => java.lang.Long.valueOf(toLong(value)) }
  }

  override def directWriter(schema: Schema): DirectWriter[T] = {
    // encode validates the logical type with the generic path's error.
    encode(schema)
    if (!NumberDirectWriter.isNumeric(schema)) new GenericFallbackWriter(this, schema)
    else schema.getLogicalType match {
      // The same arithmetic as encode, on unboxed longs.
      case _: TimestampMillis => new LongValueDirectWriter[T](schema.getType) {
        def toLong(value: T): Long = epochMillis(value)
      }
      case _: TimestampMicros => new LongValueDirectWriter[T](schema.getType) {
        def toLong(value: T): Long = epochSeconds(value) * 1000000L + nanos(value) / 1000L
      }
      case _ => new LongValueDirectWriter[T](schema.getType) {
        def toLong(value: T): Long = epochSeconds(value) * 1000000000L + nanos(value)
      }
    }
  }