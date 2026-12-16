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
  given LocalDateEncoder: Encoder[LocalDate] = new IntValueEncoder[LocalDate](value => Math.toIntExact(value.toEpochDay))
  given Encoder[LocalTime] = LocalTimeEncoder
  given Encoder[LocalDateTime] = LocalDateTimeEncoder

  given DateEncoder: Encoder[Date] = new IntValueEncoder[Date](value => Math.toIntExact(value.toLocalDate.toEpochDay))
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
  override private[avro4s] def unionEncoding: Encoder.UnionType = Encoder.UnionType.Time

  // Avro selects a union branch by the boxed type. Milliseconds since
  // midnight always fit the physical int (at most 86,399,999).
  private val millis = new IntValueEncoder[LocalTime](value => (value.toNanoOfDay / 1000000L).toInt)

  private def nanosPerLongUnit(schema: Schema): Long = schema.getLogicalType match {
    case _: TimeMicros => 1000L
    case _ if NanosOfTheDayLogicalType.matches(schema) => 1L
    case _ => throw new Avro4sConfigurationException(s"Unsupported logical type for LocalTime: ${schema}")
  }

  override def encode(schema: Schema): LocalTime => AnyRef = schema.getLogicalType match {
    case _: TimeMillis => millis.encode(schema)
    case _ =>
      val toNanosFactor = nanosPerLongUnit(schema)
      value => java.lang.Long.valueOf(value.toNanoOfDay / toNanosFactor)
  }

  override def directWriter(schema: Schema): DirectWriter[LocalTime] = schema.getLogicalType match {
    case _: TimeMillis => millis.directWriter(schema)
    case _ =>
      val toNanosFactor = nanosPerLongUnit(schema)
      new LongValueDirectWriter[LocalTime](schema.getType) {
        def toLong(value: LocalTime): Long = value.toNanoOfDay / toNanosFactor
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
  override private[avro4s] def unionEncoding: Encoder.UnionType = Encoder.UnionType.Timestamp

  def epochMillis(temporal: T): Long
  def epochSeconds(temporal: T): Long
  def nanos(temporal: T): Long

  // Borrow a second for negative instants with a fraction: the intermediate product can
  // underflow even when the final value fits (for example Long.MinValue nanoseconds).
  private def scaledEpoch(value: T, unitsPerSecond: Long, nanosPerUnit: Long): Long = {
    val seconds = epochSeconds(value)
    val fraction = nanos(value) / nanosPerUnit
    if (seconds < 0 && fraction > 0)
      Math.addExact(Math.multiplyExact(seconds + 1, unitsPerSecond), fraction - unitsPerSecond)
    else Math.addExact(Math.multiplyExact(seconds, unitsPerSecond), fraction)
  }

  override def encode(schema: Schema): T => AnyRef = {
    val toLong: T => Long = schema.getLogicalType match {
      case _: TimestampMillis => epochMillis
      case _: TimestampMicros => t => scaledEpoch(t, 1000000L, 1000L)
      case _ if TimestampNanosLogicalType.matches(schema) => t => scaledEpoch(t, 1000000000L, 1L)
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
        def toLong(value: T): Long = scaledEpoch(value, 1000000L, 1000L)
      }
      case _ => new LongValueDirectWriter[T](schema.getType) {
        def toLong(value: T): Long = scaledEpoch(value, 1000000000L, 1L)
      }
    }
  }
