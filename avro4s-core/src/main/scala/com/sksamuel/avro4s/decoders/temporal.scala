package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.avroutils.IsoOffsetDateTime
import com.sksamuel.avro4s.schemas.{NanosOfTheDayLogicalType, TimestampNanosLogicalType}
import com.sksamuel.avro4s.{Avro4sConfigurationException, Avro4sDecodingException, Decoder, SchemaFor}
import com.sksamuel.avro4s.{DirectReader, Encoder}
import org.apache.avro.LogicalTypes.{TimeMicros, TimeMillis, TimestampMicros, TimestampMillis}
import org.apache.avro.Schema
import org.apache.avro.util.Utf8

import java.sql.{Date, Timestamp}
import java.time.format.DateTimeFormatter
import java.time.{Instant, LocalDate, LocalDateTime, LocalTime, OffsetDateTime, ZoneOffset}

trait TemporalDecoders:

  given InstantDecoder: Decoder[Instant] = new TemporalWithLogicalTypeDecoder[Instant] {
    def ofEpochMillis(millis: Long): Instant = Instant.ofEpochMilli(millis)
    def ofEpochSeconds(seconds: Long, nanos: Long): Instant = Instant.ofEpochSecond(seconds, nanos)
  }

  given TimestampDecoder: Decoder[Timestamp] = InstantDecoder.map[Timestamp](Timestamp.from)

  given DateDecoder: Decoder[Date] = LocalDateDecoder.map[Date](Date.valueOf)

  given OffsetDateTimeDecoder: Decoder[OffsetDateTime] = new Decoder[OffsetDateTime] {
    // Strings and Utf8s in the common ISO shape are parsed directly, a Utf8 from its bytes.
    // Everything else goes to the JDK formatter as before. See IsoOffsetDateTime.
    override def decode(schema: Schema): Any => OffsetDateTime = { value =>
      val fast = value match {
        case string: String => IsoOffsetDateTime.parseOrNull(string)
        case utf8: Utf8 => IsoOffsetDateTime.parseOrNull(utf8.getBytes, utf8.getByteLength)
        case _ => null
      }
      if (fast != null) fast else OffsetDateTime.parse(value.toString, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
    }

    // A STRING datum is read as a String and parsed like a String input above. The text is
    // the same as the generic path's Utf8, so both parsers give the same value or error.
    override def directReader(schema: Schema): DirectReader[OffsetDateTime] =
      if (DirectReader.isPlain(schema, Schema.Type.STRING))
        DirectReader.mapped(DirectStrings.stringReader, { (string: String) =>
          val fast = IsoOffsetDateTime.parseOrNull(string)
          if (fast != null) fast else OffsetDateTime.parse(string, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        })
      else super.directReader(schema)
  }

  given LocalDateTimeDecoder: Decoder[LocalDateTime] = new TemporalWithLogicalTypeDecoder[LocalDateTime] {

    def ofEpochMillis(millis: Long): LocalDateTime =
      LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC)

    def ofEpochSeconds(seconds: Long, nanos: Long): LocalDateTime =
      LocalDateTime.ofInstant(Instant.ofEpochSecond(seconds, nanos), ZoneOffset.UTC)
  }

  given LocalTimeDecoder: Decoder[LocalTime] = new Decoder[LocalTime] {
    override private[avro4s] def unionDecoding: Encoder.UnionType = Encoder.UnionType.Time

    override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => LocalTime =
      field.decodeAlternatives(decode)

    override def decode(schema: Schema): Any => LocalTime = {

      val toNanosFactor = schema.getLogicalType match {
        case _: TimeMicros => 1000L
        case _: TimeMillis => 1000000L
        case _ if NanosOfTheDayLogicalType.matches(schema) => 1L
        case _ => throw new Avro4sConfigurationException(s"Unsupported logical type for LocalTime: ${schema}")
      }

      { value =>
        value match {
          case l: Long => LocalTime.ofNanoOfDay(Math.multiplyExact(l, toNanosFactor))
          case i: Int => LocalTime.ofNanoOfDay(Math.multiplyExact(i.toLong, toNanosFactor))
        }
      }
    }
  }

  given LocalDateDecoder: Decoder[LocalDate] = new Decoder[LocalDate] {
    override private[avro4s] def unionDecoding: Encoder.UnionType = Encoder.UnionType.Int

    override def decode(schema: Schema): Any => LocalDate =
      Decoder.IntDecoder.map[LocalDate](i => LocalDate.ofEpochDay(i.toLong)).decode(schema)

    // An INT datum is read without its box. The direct reader of IntDecoder.map would box it
    // to pass it to the function. Other schemas fall back, as IntDecoder does.
    override def directReader(schema: Schema): DirectReader[LocalDate] =
      if (DirectReader.isPlain(schema, Schema.Type.INT)) DirectReader.of { in =>
        val days = in.readInt()
        DirectReader.guard(LocalDate.ofEpochDay(days.toLong))
      }
      else super.directReader(schema)
  }


private abstract class TemporalWithLogicalTypeDecoder[T] extends Decoder[T] {
  override private[avro4s] def unionDecoding: Encoder.UnionType = Encoder.UnionType.Timestamp

  def ofEpochMillis(millis: Long): T
  def ofEpochSeconds(seconds: Long, nanos: Long): T

  override def decode(schema: Schema): Any => T = {

    val decoder: Any => T = schema.getLogicalType match {
      case _: TimestampMillis => {
        case l: Long => ofEpochMillis(l)
        case i: Int => ofEpochMillis(i.toLong)
      }

      case _: TimestampMicros => {
        case l: Long => ofEpochSeconds(l / 1000000, l % 1000000 * 1000)
        case i: Int => ofEpochSeconds(i / 1000000, i % 1000000 * 1000)
      }

      case _ if TimestampNanosLogicalType.matches(schema) => {
        case l: Long => ofEpochSeconds(l / 1000000000, l % 1000000000)
        case other =>
          throw new Avro4sDecodingException(s"Expected a long for timestamp nanos, received $other", other)
      }

      case _ => throw new Avro4sConfigurationException(s"Unsupported logical type for temporal: ${schema}")
    }

    { value => decoder(value) }
  }

  /**
    * A LONG timestamp is a boxed Long on the generic path. Read the long directly.
    * The arithmetic is the same as in decode. Other shapes fall back.
    */
  override def directReader(schema: Schema): DirectReader[T] =
    if (!DirectReader.isPlain(schema, Schema.Type.LONG)) super.directReader(schema)
    else schema.getLogicalType match {
      case _: TimestampMillis => DirectReader.of { in =>
        val l = in.readLong()
        DirectReader.guard(ofEpochMillis(l))
      }
      case _: TimestampMicros => DirectReader.of { in =>
        val l = in.readLong()
        DirectReader.guard(ofEpochSeconds(l / 1000000, l % 1000000 * 1000))
      }
      case _ if TimestampNanosLogicalType.matches(schema) => DirectReader.of { in =>
        val l = in.readLong()
        DirectReader.guard(ofEpochSeconds(l / 1000000000, l % 1000000000))
      }
      case _ => super.directReader(schema)
    }
}
