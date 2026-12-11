package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.openjdk.jmh.annotations.*

/**
  * Union-shaped values that ScalarCodecBenchmarks does not cover: a Scala 3 enum,
  * a sealed trait enum and a sealed trait union with eight subtypes each, an enum
  * symbol whose schema is an equal copy of the prepared schema, and options of a
  * record (Some and None). Decoders receive the value that the matching encoder produced.
  */
@State(Scope.Thread)
class UnionCodecBenchmarks {
  import UnionCodecBenchmarks.*

  private val planet: Planet = Planet.Saturn
  private val weekday: Weekday = Weekday.Sat
  private val event: Event = Event7(7, "seventh")
  private val someAddress: Option[Address] = Some(Address("Main Street 1", "Amsterdam", "1011AB", Some("NL")))
  private val noAddress: Option[Address] = None

  private val planetSchema: Schema = AvroSchema[Planet]
  private val encodePlanet = planetEncoder.encode(planetSchema)
  private val decodePlanet = planetDecoder.decode(planetSchema)

  private val weekdaySchema: Schema = AvroSchema[Weekday]
  private val encodeWeekday = weekdayEncoder.encode(weekdaySchema)
  private val decodeWeekday = weekdayDecoder.decode(weekdaySchema)

  private val eventSchema: Schema = AvroSchema[Event]
  private val encodeEvent = eventEncoder.encode(eventSchema)
  private val decodeEvent = eventDecoder.decode(eventSchema)

  private val addressOptionSchema: Schema = AvroSchema[Option[Address]]
  private val encodeAddressOption = addressOptionEncoder.encode(addressOptionSchema)
  private val decodeAddressOption = addressOptionDecoder.decode(addressOptionSchema)

  private val planetValue = encodePlanet(planet)
  private val weekdayValue = encodeWeekday(weekday)
  // The same symbol, but carrying an equal schema object that the decoder was not prepared with.
  private val weekdayCopyValue = new GenericData.EnumSymbol(new Schema.Parser().parse(weekdaySchema.toString), "Sat")
  private val eventValue = encodeEvent(event)
  private val someAddressValue = encodeAddressOption(someAddress)
  private val noAddressValue = encodeAddressOption(noAddress)

  @Setup(Level.Trial)
  def checkFixtures(): Unit = {
    require(decodePlanet(planetValue) == planet)
    require(decodeWeekday(weekdayValue) == weekday)
    require(decodeWeekday(weekdayCopyValue) == weekday)
    require(decodeEvent(eventValue) == event)
    require(decodeAddressOption(someAddressValue) == someAddress)
    require(decodeAddressOption(noAddressValue) == noAddress)
  }

  @Benchmark def scala3EnumEncode(): AnyRef = encodePlanet(planet)
  @Benchmark def scala3EnumDecode(): Planet = decodePlanet(planetValue)
  @Benchmark def wideEnumEncode(): AnyRef = encodeWeekday(weekday)
  @Benchmark def wideEnumDecode(): Weekday = decodeWeekday(weekdayValue)
  @Benchmark def wideEnumDecodeOtherSchema(): Weekday = decodeWeekday(weekdayCopyValue)
  @Benchmark def wideUnionEncode(): AnyRef = encodeEvent(event)
  @Benchmark def wideUnionDecode(): Event = decodeEvent(eventValue)
  @Benchmark def optionRecordSomeEncode(): AnyRef = encodeAddressOption(someAddress)
  @Benchmark def optionRecordSomeDecode(): Option[Address] = decodeAddressOption(someAddressValue)
  @Benchmark def optionRecordNoneEncode(): AnyRef = encodeAddressOption(noAddress)
  @Benchmark def optionRecordNoneDecode(): Option[Address] = decodeAddressOption(noAddressValue)
}

object UnionCodecBenchmarks {
  enum Planet {
    case Mercury, Venus, Earth, Mars, Jupiter, Saturn, Uranus, Neptune
  }

  sealed trait Weekday
  object Weekday {
    case object Mon extends Weekday
    case object Tue extends Weekday
    case object Wed extends Weekday
    case object Thu extends Weekday
    case object Fri extends Weekday
    case object Sat extends Weekday
    case object Sun extends Weekday
    case object Holiday extends Weekday
  }

  sealed trait Event
  final case class Event0(id: Int, label: String) extends Event
  final case class Event1(id: Int, label: String) extends Event
  final case class Event2(id: Int, label: String) extends Event
  final case class Event3(id: Int, label: String) extends Event
  final case class Event4(id: Int, label: String) extends Event
  final case class Event5(id: Int, label: String) extends Event
  final case class Event6(id: Int, label: String) extends Event
  final case class Event7(id: Int, label: String) extends Event

  final case class Address(street: String, city: String, zip: String, country: Option[String])

  // Each derived summon expands the whole derivation, so keep them in separate vals.
  val planetEncoder: Encoder[Planet] = Encoder[Planet]
  val planetDecoder: Decoder[Planet] = Decoder[Planet]
  val weekdayEncoder: Encoder[Weekday] = Encoder[Weekday]
  val weekdayDecoder: Decoder[Weekday] = Decoder[Weekday]
  val eventEncoder: Encoder[Event] = Encoder[Event]
  val eventDecoder: Decoder[Event] = Decoder[Event]
  val addressOptionEncoder: Encoder[Option[Address]] = Encoder[Option[Address]]
  val addressOptionDecoder: Decoder[Option[Address]] = Decoder[Option[Address]]
}
