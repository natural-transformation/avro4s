package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.openjdk.jmh.annotations.*

import java.time.{Instant, LocalDateTime}
import java.util.UUID

/**
  * Prepared codecs for single values: logical types, options, eithers, a
  * sealed-trait enum and a sealed-trait union. Decoders receive the value that
  * the matching encoder produced.
  */
@State(Scope.Thread)
class ScalarCodecBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  private def codec[T](using schemaFor: SchemaFor[T], encoder: Encoder[T], decoder: Decoder[T]): (T => AnyRef, Any => T) = {
    val schema = schemaFor.schema
    (encoder.encode(schema), decoder.decode(schema))
  }

  private val string = "a reasonably sized string value"
  private val uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000")
  private val decimal = BigDecimal("298.49")
  private val instant = Instant.ofEpochMilli(1765200000123L)
  private val localDateTime = LocalDateTime.of(2026, 12, 8, 13, 45, 30, 123456789)
  private val someString: Option[String] = Some(string)
  private val someInt: Option[Int] = Some(100200)
  private val left: Either[String, Int] = Left(string)
  private val right: Either[String, Int] = Right(100200)
  private val status: Status = Status.Suspended
  private val payment: Payment = BankTransfer("NL91ABNA0417164300", Some("ABNANL2A"))

  private val (encodeString, _) = codec[String]
  private val (encodeUuid, decodeUuid) = codec[UUID]
  private val (encodeDecimal, decodeDecimal) = codec[BigDecimal]
  private val (encodeInstant, decodeInstant) = codec[Instant]
  private val (encodeLocalDateTime, decodeLocalDateTime) = codec[LocalDateTime]
  private val (encodeSomeString, decodeSomeString) = codec[Option[String]]
  private val (encodeSomeInt, decodeSomeInt) = codec[Option[Int]]
  private val (encodeEither, decodeEither) = codec[Either[String, Int]]
  private val encodeStatus = statusEncoder.encode(statusSchema)
  private val decodeStatus = statusDecoder.decode(statusSchema)
  private val encodePayment = paymentEncoder.encode(paymentSchema)
  private val decodePayment = paymentDecoder.decode(paymentSchema)

  private val uuidValue = encodeUuid(uuid)
  private val decimalValue = encodeDecimal(decimal)
  private val instantValue = encodeInstant(instant)
  private val localDateTimeValue = encodeLocalDateTime(localDateTime)
  private val someStringValue = encodeSomeString(someString)
  private val someIntValue = encodeSomeInt(someInt)
  private val leftValue = encodeEither(left)
  private val rightValue = encodeEither(right)
  private val statusValue = encodeStatus(status)
  private val paymentValue = encodePayment(payment)

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    require(decodeUuid(uuidValue) == uuid)
    require(decodeDecimal(decimalValue) == decimal)
    require(decodeInstant(instantValue) == instant)
    require(decodeLocalDateTime(localDateTimeValue) == localDateTime)
    require(decodeSomeString(someStringValue) == someString)
    require(decodeSomeInt(someIntValue) == someInt)
    require(decodeEither(leftValue) == left)
    require(decodeEither(rightValue) == right)
    require(decodeStatus(statusValue) == status)
    require(decodePayment(paymentValue) == payment)
  }

  @Benchmark def stringEncode(): AnyRef = encodeString(string)
  @Benchmark def uuidEncode(): AnyRef = encodeUuid(uuid)
  @Benchmark def uuidDecode(): UUID = decodeUuid(uuidValue)
  @Benchmark def decimalEncode(): AnyRef = encodeDecimal(decimal)
  @Benchmark def decimalDecode(): BigDecimal = decodeDecimal(decimalValue)
  @Benchmark def instantEncode(): AnyRef = encodeInstant(instant)
  @Benchmark def instantDecode(): Instant = decodeInstant(instantValue)
  @Benchmark def localDateTimeEncode(): AnyRef = encodeLocalDateTime(localDateTime)
  @Benchmark def localDateTimeDecode(): LocalDateTime = decodeLocalDateTime(localDateTimeValue)
  @Benchmark def optionStringEncode(): AnyRef = encodeSomeString(someString)
  @Benchmark def optionStringDecode(): Option[String] = decodeSomeString(someStringValue)
  @Benchmark def optionIntEncode(): AnyRef = encodeSomeInt(someInt)
  @Benchmark def optionIntDecode(): Option[Int] = decodeSomeInt(someIntValue)
  @Benchmark def eitherLeftEncode(): AnyRef = encodeEither(left)
  @Benchmark def eitherLeftDecode(): Either[String, Int] = decodeEither(leftValue)
  @Benchmark def eitherRightEncode(): AnyRef = encodeEither(right)
  @Benchmark def eitherRightDecode(): Either[String, Int] = decodeEither(rightValue)
  @Benchmark def enumEncode(): AnyRef = encodeStatus(status)
  @Benchmark def enumDecode(): Status = decodeStatus(statusValue)
  @Benchmark def unionEncode(): AnyRef = encodePayment(payment)
  @Benchmark def unionDecode(): Payment = decodePayment(paymentValue)
}
