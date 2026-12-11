package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.Schema

import java.time.Instant
import java.util.UUID

/**
  * A representative business payload. Unlike the primitive-only record fixtures,
  * it mixes strings, options, a sealed-trait enum, a sealed-trait union, nested
  * records, collections, a map and logical types.
  *
  * Each typeclass is summoned once here. Every summon expands the complete
  * derivation inline, so benchmark classes must share these instances.
  */
object DomainFixtures {

  sealed trait Status
  object Status {
    case object Active extends Status
    case object Suspended extends Status
    case object Closed extends Status
  }

  sealed trait Payment
  final case class Card(number: String, expiryMonth: Int, expiryYear: Int) extends Payment
  final case class BankTransfer(iban: String, bic: Option[String]) extends Payment
  final case class Voucher(code: String, amount: Double) extends Payment

  final case class Address(street: String, city: String, zip: String, country: Option[String])
  final case class LineItem(sku: String, quantity: Int, unitPrice: Double, tags: List[String])

  final case class Order(id: UUID,
                         customer: String,
                         email: Option[String],
                         status: Status,
                         payment: Payment,
                         shipping: Address,
                         billing: Option[Address],
                         items: List[LineItem],
                         attributes: Map[String, String],
                         created: Instant,
                         total: BigDecimal,
                         loyaltyPoints: Long,
                         notes: Option[String],
                         scores: Vector[Int])

  /** More than 22 fields, so construction cannot use a plain TupleN. */
  final case class Wide30(l01: Long, l02: Long, l03: Long, l04: Long, l05: Long,
                          l06: Long, l07: Long, l08: Long, l09: Long, l10: Long,
                          i01: Int, i02: Int, i03: Int, i04: Int, i05: Int,
                          d01: Double, d02: Double, d03: Double, d04: Double, d05: Double,
                          s01: String, s02: String, s03: String, s04: String, s05: String,
                          b01: Boolean, b02: Boolean, b03: Boolean,
                          o01: Option[Int], o02: Option[String])

  /** Decoded from an older writer schema: reordered fields and one missing field. */
  final case class Evolved(first: Int, second: String, added: Int = 7)

  val shipping: Address = Address("12 Harbour Street", "Rotterdam", "3011 AB", Some("NL"))

  val items: List[LineItem] = List(
    LineItem("SKU-1001", 2, 19.99, List("fragile", "gift")),
    LineItem("SKU-2002", 1, 249.5, Nil),
    LineItem("SKU-3003", 12, 0.75, List("bulk")))

  // Millisecond precision and scale 2 survive the default logical types.
  val order: Order = Order(
    id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),
    customer = "Ada Lovelace",
    email = Some("ada@example.org"),
    status = Status.Active,
    payment = Card("4111111111111111", 12, 2030),
    shipping = shipping,
    billing = Some(Address("1 Main Square", "Utrecht", "3511 AA", None)),
    items = items,
    attributes = Map("channel" -> "web", "campaign" -> "winter", "locale" -> "nl-NL"),
    created = Instant.ofEpochMilli(1765200000123L),
    total = BigDecimal("298.49"),
    loyaltyPoints = 120045L,
    notes = None,
    scores = Vector(1001, 1002, 1003, 1004, 1005, 1006, 1007, 1008))

  val wide30: Wide30 = Wide30(
    1001L, 1002L, 1003L, 1004L, 1005L, 1006L, 1007L, 1008L, 1009L, 1010L,
    2001, 2002, 2003, 2004, 2005,
    3.25, 4.25, 5.25, 6.25, 7.25,
    "alpha", "bravo", "charlie", "delta", "echo",
    true, false, true,
    Some(4004), None)

  val orderSchemaFor: SchemaFor[Order] = SchemaFor[Order]
  val orderSchema: Schema = AvroSchema[Order](using orderSchemaFor)
  val orderEncoder: Encoder[Order] = Encoder[Order]
  val orderDecoder: Decoder[Order] = Decoder[Order]

  val wide30Schema: Schema = AvroSchema[Wide30]
  val wide30Encoder: Encoder[Wide30] = Encoder[Wide30]
  val wide30Decoder: Decoder[Wide30] = Decoder[Wide30]

  val evolvedSchema: Schema = AvroSchema[Evolved]
  val evolvedDecoder: Decoder[Evolved] = Decoder[Evolved]

  val statusSchema: Schema = AvroSchema[Status]
  val statusEncoder: Encoder[Status] = Encoder[Status]
  val statusDecoder: Decoder[Status] = Decoder[Status]

  val paymentSchema: Schema = AvroSchema[Payment]
  val paymentEncoder: Encoder[Payment] = Encoder[Payment]
  val paymentDecoder: Decoder[Payment] = Decoder[Payment]
}
