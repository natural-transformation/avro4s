package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.openjdk.jmh.annotations.*

import java.time.Instant
import java.util.UUID

/**
  * Splits `DomainCodecBenchmarks.encodeOrder` into one benchmark per field of [[DomainFixtures.Order]].
  * Each field encoder is prepared with the field's schema from the Order schema, as the record encoder
  * does. The sum of these allocations plus the Order record itself (its value array, the ArraySeq
  * wrapper and the ImmutableRecord) accounts for the bytes of `encodeOrder`.
  *
  * The derived child encoders are summoned once each, in their own vals.
  */
@State(Scope.Thread)
class OrderFieldEncodeBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  private def fieldSchema(name: String): Schema = orderSchema.getField(name).schema()

  private val addressEncoder: Encoder[Address] = Encoder[Address]
  private val lineItemsEncoder: Encoder[List[LineItem]] = Encoder[List[LineItem]]

  private val id = Encoder[UUID].encode(fieldSchema("id"))
  private val customer = Encoder[String].encode(fieldSchema("customer"))
  private val email = Encoder[Option[String]].encode(fieldSchema("email"))
  private val status = statusEncoder.encode(fieldSchema("status"))
  private val payment = paymentEncoder.encode(fieldSchema("payment"))
  private val shipping = addressEncoder.encode(fieldSchema("shipping"))
  private val billing = new com.sksamuel.avro4s.encoders.OptionEncoder[Address](addressEncoder).encode(fieldSchema("billing"))
  private val items = lineItemsEncoder.encode(fieldSchema("items"))
  private val attributes = Encoder[Map[String, String]].encode(fieldSchema("attributes"))
  private val created = Encoder[Instant].encode(fieldSchema("created"))
  private val total = Encoder[BigDecimal].encode(fieldSchema("total"))
  private val loyaltyPoints = Encoder[Long].encode(fieldSchema("loyaltyPoints"))
  private val notes = Encoder[Option[String]].encode(fieldSchema("notes"))
  private val scores = Encoder[Vector[Int]].encode(fieldSchema("scores"))

  @Benchmark def fieldId(): AnyRef = id(order.id)
  @Benchmark def fieldCustomer(): AnyRef = customer(order.customer)
  @Benchmark def fieldEmail(): AnyRef = email(order.email)
  @Benchmark def fieldStatus(): AnyRef = status(order.status)
  @Benchmark def fieldPayment(): AnyRef = payment(order.payment)
  @Benchmark def fieldShipping(): AnyRef = shipping(order.shipping)
  @Benchmark def fieldBilling(): AnyRef = billing(order.billing)
  @Benchmark def fieldItems(): AnyRef = items(order.items)
  @Benchmark def fieldAttributes(): AnyRef = attributes(order.attributes)
  @Benchmark def fieldCreated(): AnyRef = created(order.created)
  @Benchmark def fieldTotal(): AnyRef = total(order.total)
  // The record encoder passes the box that productElement returns, through the erased apply.
  @Benchmark def fieldLoyaltyPoints(): AnyRef = loyaltyPoints.asInstanceOf[Any => AnyRef](order.productElement(11))
  @Benchmark def fieldNotes(): AnyRef = notes(order.notes)
  @Benchmark def fieldScores(): AnyRef = scores(order.scores)
}
