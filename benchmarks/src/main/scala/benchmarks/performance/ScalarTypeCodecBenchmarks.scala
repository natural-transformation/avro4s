package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.{LogicalTypes, Schema, SchemaBuilder}
import org.openjdk.jmh.annotations.*

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.sql.Timestamp
import java.time.{LocalDate, LocalTime, OffsetDateTime, ZoneOffset}
import java.util.UUID
import org.apache.avro.util.Utf8

/**
  * Prepared codecs for the scalar paths that [[ScalarCodecBenchmarks]] does not cover:
  * dates and times, byte sequences, fixed-size strings and bytes, and decimals
  * stored as fixed or as string. Decoders receive the value that the matching
  * encoder produced. The `*FromReader` cases instead decode a Utf8 built from bytes,
  * without a cached String, which is what Avro's datum reader hands over.
  */
@State(Scope.Thread)
class ScalarTypeCodecBenchmarks extends CodecBenchmarkParams {

  private def codec[T](schema: Schema)(using encoder: Encoder[T], decoder: Decoder[T]): (T => AnyRef, Any => T) =
    (encoder.encode(schema), decoder.decode(schema))

  private def codec[T](using schemaFor: SchemaFor[T], encoder: Encoder[T], decoder: Decoder[T]): (T => AnyRef, Any => T) =
    codec[T](schemaFor.schema)

  private val string = "a reasonably sized string value"
  private val localDate = LocalDate.of(2026, 12, 8)
  private val localTime = LocalTime.of(13, 45, 30, 123456789)
  private val timestamp = Timestamp.from(java.time.Instant.ofEpochMilli(1765200000123L))
  private val offsetDateTime = OffsetDateTime.of(2026, 12, 8, 13, 45, 30, 123456789, ZoneOffset.ofHours(2))
  private val bytes = string.getBytes(StandardCharsets.UTF_8)
  private val byteBuffer = ByteBuffer.wrap(bytes)
  private val byteList = bytes.toList
  private val decimal = BigDecimal("298.49")

  private val fixedStringSchema = SchemaBuilder.fixed("FixedString").size(40)
  private val fixedBytesSchema = SchemaBuilder.fixed("FixedBytes").size(40)
  private val decimalFixedSchema = LogicalTypes.decimal(8, 2).addToSchema(SchemaBuilder.fixed("FixedDecimal").size(8))
  private val decimalStringSchema = BigDecimals.AsString.schema

  private val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")

  private val (encodeString, decodeString) = codec[String]
  private val (_, decodeUuid) = codec[UUID]
  private val (encodeLocalDate, decodeLocalDate) = codec[LocalDate]
  private val (encodeLocalTime, decodeLocalTime) = codec[LocalTime]
  private val (encodeTimestamp, decodeTimestamp) = codec[Timestamp]
  private val (encodeOffsetDateTime, decodeOffsetDateTime) = codec[OffsetDateTime]
  private val (encodeByteArray, decodeByteArray) = codec[Array[Byte]]
  private val (encodeByteBuffer, decodeByteBuffer) = codec[ByteBuffer](SchemaFor[Array[Byte]].schema)
  private val (encodeByteList, decodeByteList) = codec[List[Byte]]
  private val (encodeFixedString, decodeFixedString) = codec[String](fixedStringSchema)
  private val (encodeFixedBytes, decodeFixedBytes) = codec[Array[Byte]](fixedBytesSchema)
  private val (encodeDecimalFixed, decodeDecimalFixed) = codec[BigDecimal](decimalFixedSchema)
  private val (encodeDecimalString, decodeDecimalString) = codec[BigDecimal](decimalStringSchema)

  private val stringValue = encodeString(string)
  private val localDateValue = encodeLocalDate(localDate)
  private val localTimeValue = encodeLocalTime(localTime)
  private val timestampValue = encodeTimestamp(timestamp)
  private val offsetDateTimeValue = encodeOffsetDateTime(offsetDateTime)
  private val byteArrayValue = encodeByteArray(bytes)
  private val byteBufferValue = encodeByteBuffer(byteBuffer)
  private val byteListValue = encodeByteList(byteList)
  private val fixedStringValue = encodeFixedString(string)
  private val fixedBytesValue = encodeFixedBytes(bytes)
  private val decimalFixedValue = encodeDecimalFixed(decimal)
  private val decimalStringValue = encodeDecimalString(decimal)
  private def readerUtf8(text: String) = new Utf8(text.getBytes(StandardCharsets.UTF_8))
  private val uuidReaderValue = readerUtf8(uuid.toString)
  private val offsetDateTimeReaderValue = readerUtf8(offsetDateTime.toString)
  private val stringReaderValue = readerUtf8(string)

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    require(decodeString(stringValue) == string)
    require(decodeLocalDate(localDateValue) == localDate)
    require(decodeLocalTime(localTimeValue) == localTime)
    require(decodeTimestamp(timestampValue) == timestamp)
    require(decodeOffsetDateTime(offsetDateTimeValue) == offsetDateTime)
    require(decodeByteArray(byteArrayValue).sameElements(bytes))
    require(decodeByteBuffer(byteBufferValue) == byteBuffer)
    require(decodeByteList(byteListValue) == byteList)
    require(decodeFixedBytes(fixedBytesValue).take(bytes.length).sameElements(bytes))
    require(decodeDecimalFixed(decimalFixedValue) == decimal)
    require(decodeDecimalString(decimalStringValue) == decimal)
    require(decodeUuid(uuidReaderValue) == uuid)
    require(decodeOffsetDateTime(offsetDateTimeReaderValue) == offsetDateTime)
  }

  @Benchmark def stringDecode(): String = decodeString(stringValue)
  @Benchmark def localDateEncode(): AnyRef = encodeLocalDate(localDate)
  @Benchmark def localDateDecode(): LocalDate = decodeLocalDate(localDateValue)
  @Benchmark def localTimeEncode(): AnyRef = encodeLocalTime(localTime)
  @Benchmark def localTimeDecode(): LocalTime = decodeLocalTime(localTimeValue)
  @Benchmark def timestampEncode(): AnyRef = encodeTimestamp(timestamp)
  @Benchmark def timestampDecode(): Timestamp = decodeTimestamp(timestampValue)
  @Benchmark def offsetDateTimeEncode(): AnyRef = encodeOffsetDateTime(offsetDateTime)
  @Benchmark def offsetDateTimeDecode(): OffsetDateTime = decodeOffsetDateTime(offsetDateTimeValue)
  @Benchmark def byteArrayEncode(): AnyRef = encodeByteArray(bytes)
  @Benchmark def byteArrayDecode(): Array[Byte] = decodeByteArray(byteArrayValue)
  @Benchmark def byteBufferEncode(): AnyRef = encodeByteBuffer(byteBuffer)
  @Benchmark def byteBufferDecode(): ByteBuffer = decodeByteBuffer(byteBufferValue)
  @Benchmark def byteListEncode(): AnyRef = encodeByteList(byteList)
  @Benchmark def byteListDecode(): List[Byte] = decodeByteList(byteListValue)
  @Benchmark def fixedStringEncode(): AnyRef = encodeFixedString(string)
  @Benchmark def fixedStringDecode(): String = decodeFixedString(fixedStringValue)
  @Benchmark def fixedBytesEncode(): AnyRef = encodeFixedBytes(bytes)
  @Benchmark def fixedBytesDecode(): Array[Byte] = decodeFixedBytes(fixedBytesValue)
  @Benchmark def decimalFixedEncode(): AnyRef = encodeDecimalFixed(decimal)
  @Benchmark def decimalFixedDecode(): BigDecimal = decodeDecimalFixed(decimalFixedValue)
  @Benchmark def decimalStringEncode(): AnyRef = encodeDecimalString(decimal)
  @Benchmark def decimalStringDecode(): BigDecimal = decodeDecimalString(decimalStringValue)

  // The Utf8 caches the String that toString builds, so each call gets a fresh Utf8
  // over the same bytes, as the datum reader would produce. Its 32 bytes are part of
  // every measurement below and are not counted as decoder allocation.
  @Benchmark def stringDecodeFromReader(): String = decodeString(new Utf8(stringReaderValue.getBytes))
  @Benchmark def uuidDecodeFromReader(): UUID = decodeUuid(new Utf8(uuidReaderValue.getBytes))
  @Benchmark def offsetDateTimeDecodeFromReader(): OffsetDateTime = decodeOffsetDateTime(new Utf8(offsetDateTimeReaderValue.getBytes))
}
