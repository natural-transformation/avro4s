package benchmarks.performance

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.kafka.GenericSerde
import org.apache.avro.generic.{GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.{DecoderFactory, EncoderFactory}
import org.scalacheck.{Arbitrary, Gen, Properties}
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream
import java.time.Instant
import scala.util.Using

/** Validate the payloads and APIs compared in the report without timing assertions. */
object OrderStreamProperties extends Properties("Order benchmark workloads") {
  import DomainFixtures.*

  private val text = Gen.frequency(
    4 -> Gen.alphaNumStr, 1 -> Gen.oneOf("", "€", "🍵", "\u0000", "é" * 650, "a" * 8193))
  private val payment = Gen.oneOf[Payment](
    Card("card", 12, 2030), BankTransfer("account", None), BankTransfer("account", Some("code")),
    Voucher("voucher", 2.5))
  private val orders = for {
    id <- Gen.uuid
    customer <- text
    email <- Gen.option(text)
    state <- Gen.oneOf(Status.Active, Status.Suspended, Status.Closed)
    method <- payment
    address <- Gen.option(Gen.const(shipping))
    count <- Gen.choose(0, 6)
    cart <- Gen.listOfN(count, Gen.oneOf(items))
    attrs <- Gen.listOfN(count, Gen.zip(Gen.alphaNumStr, text))
    time <- Arbitrary.arbitrary[Long]
    cents <- Gen.choose(-99999999L, 99999999L)
    points <- Arbitrary.arbitrary[Long]
    notes <- Gen.option(text)
    scores <- Gen.listOfN(count, Arbitrary.arbitrary[Int])
  } yield Order(id, customer, email, state, method, shipping, address, cart, attrs.toMap,
    Instant.ofEpochMilli(time), BigDecimal(cents, 2), points, notes, scores.toVector)

  private val batches = for {
    row <- orders
    count <- Gen.oneOf(1, 2, 8, StreamFixtures.batchSize)
    offset <- Gen.choose(0, count - 1)
  } yield StreamFixtures.batch.take(count).updated(offset, row)

  private val encode = orderEncoder.encode(orderSchema)
  private val decode = orderDecoder.decode(orderSchema)
  private val serde = new GenericSerde[Order]()(using orderSchemaFor, orderEncoder, orderDecoder)
  private def generic(rows: Seq[Order]): Array[Byte] = {
    val bytes = new ByteArrayOutputStream()
    val out = EncoderFactory.get().binaryEncoder(bytes, null)
    val writer = new GenericDatumWriter[AnyRef](orderSchema)
    rows.foreach(v => writer.write(encode(v), out))
    out.flush()
    bytes.toByteArray
  }

  private def write(builder: AvroOutputStreamBuilder[Order], rows: Seq[Order]): Array[Byte] = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(builder.to(bytes).build())(_.write(rows))
    bytes.toByteArray
  }

  property("Kafka reuses a serde across unrelated messages and preserves prior message bytes") =
    forAll(orders, orders) { (a, b) =>
      val first = serde.serialize("orders", a)
      val second = serde.serialize("orders", b)
      first.sameElements(generic(List(a))) && second.sameElements(generic(List(b))) &&
        serde.deserialize("orders", second) == b && serde.deserialize("orders", first) == a
    }

  property("5.3.0 Order bytes remain interchangeable with new Kafka messages and binary records") = {
    val fixture = "/avro4s-5.3.0/order.bin"
    val stream = getClass.getResourceAsStream(fixture)
    require(stream != null, s"Missing released Order fixture $fixture")
    val released = Using.resource(stream)(_.readAllBytes())
    val compatible = serde.deserialize("orders", released) == order &&
      serde.serialize("orders", order).sameElements(released)
    forAll(orders, orders) { (before, after) =>
      val first = serde.serialize("orders", before)
      val last = serde.serialize("orders", after)
      val expected = first ++ released ++ last
      val rows = List(before, order, after)
      val in = AvroInputStream.binary[Order](using orderDecoder).from(expected).build(orderSchema, orderSchema)
      Using.resource(in)(_.iterator.toList) == rows && compatible &&
        write(AvroOutputStream.binary(orderSchema, orderEncoder), rows).sameElements(expected)
    }
  }

  property("binary batches agree with independent Avro framing in both directions") = forAll(batches) { rows =>
    val bytes = write(AvroOutputStream.binary(orderSchema, orderEncoder), rows)
    val expected = generic(rows)
    val input = DecoderFactory.get().binaryDecoder(bytes, null)
    val reader = new GenericDatumReader[AnyRef](orderSchema)
    val stream = AvroInputStream.binary[Order](using orderDecoder).from(expected).build(orderSchema, orderSchema)
    Using.resource(stream) { in =>
      bytes.sameElements(expected) && rows.forall(row => decode(reader.read(null, input)) == row) &&
        input.isEnd && in.iterator.toVector == rows
    }
  }

  property("file header and explicit schema reads preserve the order and length of a batch") =
    forAll(batches) { rows =>
      val bytes = write(AvroOutputStream.data(orderSchema, orderEncoder), rows)
      def input = AvroInputStream.data[Order](using orderDecoder).from(bytes)
      Using.resource(input.build)(_.iterator.toVector) == rows &&
        Using.resource(input.build(orderSchema, orderSchema))(_.iterator.toVector) == rows
    }
}
