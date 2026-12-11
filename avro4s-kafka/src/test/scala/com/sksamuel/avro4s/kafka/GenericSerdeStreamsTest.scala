package com.sksamuel.avro4s.kafka

import com.sksamuel.avro4s.{AvroFormat, AvroOutputStream, Decoder, Encoder, SchemaFor}
import org.apache.avro.Schema
import org.apache.avro.file.{CodecFactory, DataFileWriter}
import org.apache.avro.generic.GenericDatumWriter
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.util.concurrent.{Callable, CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import scala.util.Using

case class SerdeLine(sku: String, quantity: Int, price: Double, tags: List[String])
case class SerdeOrder(id: String, lines: List[SerdeLine], attributes: Map[String, String], note: Option[String], payload: Array[Byte])

object GenericSerdeStreamsTest {
  val schemaFor: SchemaFor[SerdeOrder] = SchemaFor[SerdeOrder]
  val encoder: Encoder[SerdeOrder] = Encoder[SerdeOrder]
  val decoder: Decoder[SerdeOrder] = Decoder[SerdeOrder]

  // Counted in this object, not in the codecs: a Java-serialized codec would take its own
  // counter along, and the preparations of the restored codec would go unseen.
  private val encoderPreparations = new AtomicInteger()
  private val decoderPreparations = new AtomicInteger()

  /** Counts preparations; delegates everything else. Serializable like any encoder. */
  final class CountingEncoder[T](underlying: Encoder[T]) extends Encoder[T] {
    def encode(schema: Schema): T => AnyRef = { encoderPreparations.incrementAndGet(); underlying.encode(schema) }
  }

  final class CountingDecoder[T](underlying: Decoder[T]) extends Decoder[T] {
    def decode(schema: Schema): Any => T = { decoderPreparations.incrementAndGet(); underlying.decode(schema) }
  }

  def countingSerde(format: AvroFormat = AvroFormat.Binary): GenericSerde[SerdeOrder] =
    new GenericSerde[SerdeOrder](format)(using schemaFor, new CountingEncoder(encoder), new CountingDecoder(decoder))

  /** How often `body` prepares a counting encoder and a counting decoder. */
  def preparations(body: => Any): (Int, Int) = {
    val (encoders, decoders) = (encoderPreparations.get(), decoderPreparations.get())
    body
    (encoderPreparations.get() - encoders, decoderPreparations.get() - decoders)
  }

  def order(i: Int, lines: Int): SerdeOrder = SerdeOrder(
    s"order-$i",
    List.tabulate(lines)(n => SerdeLine(s"sku-$i-$n", n, n * 1.5, List.fill(n % 3)(s"tag-$n"))),
    Map("channel" -> "web", "index" -> i.toString),
    if (i % 2 == 0) Some(s"note-$i") else None,
    Array.tabulate(i % 7)(_.toByte))

  /** The bytes of a binary output stream that prepares its own codec. */
  def referenceBinary(value: SerdeOrder): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val stream = AvroOutputStream.binary[SerdeOrder](using schemaFor, encoder).to(out).build()
    stream.write(value)
    stream.close()
    out.toByteArray
  }

  /** A container file with one record, written by Avro alone. */
  def referenceData(value: SerdeOrder): Array[Byte] = {
    val out = new ByteArrayOutputStream()
    val writer = new DataFileWriter[AnyRef](new GenericDatumWriter[AnyRef](schemaFor.schema))
    writer.setCodec(CodecFactory.nullCodec())
    writer.create(schemaFor.schema, out)
    writer.append(encoder.encode(schemaFor.schema)(value))
    writer.close()
    out.toByteArray
  }

  /**
    * A container file without its random sync marker. The file ends with the marker, and
    * has it once more after the header. One char per byte, so the text search is exact.
    */
  def withoutSyncMarker(container: Array[Byte]): Array[Byte] = {
    val text = new String(container, "ISO-8859-1")
    text.replace(text.takeRight(16), "<sync>").getBytes("ISO-8859-1")
  }

  def same(a: SerdeOrder, b: SerdeOrder): Boolean =
    a.copy(payload = Array.emptyByteArray) == b.copy(payload = Array.emptyByteArray) && a.payload.sameElements(b.payload)

  def roundTrip[A](value: A): A = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray)))(_.readObject().asInstanceOf[A])
  }
}

class GenericSerdeStreamsTest extends AnyFlatSpec with Matchers {
  import GenericSerdeStreamsTest.*

  /** Sends five orders through the serde and back. */
  private def sendOrders(serde: GenericSerde[SerdeOrder]): Unit =
    for (i <- 1 to 5) same(serde.deserialize("topic", serde.serialize("topic", order(i, i))), order(i, i)) shouldBe true

  "binary serde" should "write the same bytes as a binary output stream, for small and large messages" in {
    val serde = new GenericSerde[SerdeOrder]()(using schemaFor, encoder, decoder)
    // 0 lines is not much more than the first scratch array of 128 bytes; 200 lines is far above 2 KiB.
    for (lines <- List(0, 1, 10, 40, 200); i <- 0 to 3) {
      val value = order(i, lines)
      val bytes = serde.serialize("topic", value)
      bytes shouldBe referenceBinary(value)
      same(serde.deserialize("topic", bytes), value) shouldBe true
    }
  }

  it should "prepare its encoder and decoder once for many messages" in {
    preparations(countingSerde()) shouldBe (0, 0)
    val serde = countingSerde()
    preparations(sendOrders(serde)) shouldBe (1, 1)
    preparations(sendOrders(serde)) shouldBe (0, 0)
  }

  it should "prepare once again after Java serialization, whether it was used before or not" in {
    for (format <- List(AvroFormat.Binary, AvroFormat.Json, AvroFormat.Data)) {
      val serde = countingSerde(format)
      val unused = roundTrip(serde)
      sendOrders(serde)
      // Nothing that the used serde prepared is in its serialized form.
      val used = roundTrip(serde)
      val expected = preparations(sendOrders(countingSerde(format)))
      expected._1 shouldBe 1
      preparations(sendOrders(unused)) shouldBe expected
      preparations(sendOrders(used)) shouldBe expected
    }
  }

  it should "retry a failed preparation on the next message" in {
    val attempts = new AtomicInteger()
    val failingOnce = new Encoder[SerdeOrder] {
      def encode(schema: Schema): SerdeOrder => AnyRef = {
        if (attempts.incrementAndGet() == 1) throw new IllegalStateException("preparation failed")
        encoder.encode(schema)
      }
    }
    val serde = new GenericSerde[SerdeOrder]()(using schemaFor, failingOnce, decoder)
    intercept[IllegalStateException](serde.serialize("t", order(1, 1))).getMessage shouldBe "preparation failed"
    serde.serialize("t", order(1, 1)) shouldBe referenceBinary(order(1, 1))
    serde.serialize("t", order(2, 1)) shouldBe referenceBinary(order(2, 1))
    attempts.get() shouldBe 2
  }

  it should "serialize and deserialize from many threads at once" in {
    val serde = new GenericSerde[SerdeOrder]()(using schemaFor, encoder, decoder)
    val start = new CountDownLatch(1)
    val executor = Executors.newFixedThreadPool(8)
    try {
      val results = (1 to 64).map { i =>
        executor.submit(new Callable[Boolean] {
          override def call(): Boolean = {
            require(start.await(10, TimeUnit.SECONDS), "Timed out waiting for test start")
            val bytes = serde.serialize("t", order(i, i % 5))
            java.util.Arrays.equals(bytes, referenceBinary(order(i, i % 5))) &&
              same(serde.deserialize("t", bytes), order(i, i % 5))
          }
        })
      }
      start.countDown()
      results.map(_.get(30, TimeUnit.SECONDS)).forall(identity) shouldBe true
    } finally {
      start.countDown()
      executor.shutdownNow()
    }
  }

  it should "keep mutable prepared encoder state separate between overlapping calls" in {
    val firstEntered = new CountDownLatch(1)
    val secondStored = new CountDownLatch(1)
    val statefulEncoder = new Encoder[SerdeOrder] {
      def encode(schema: Schema): SerdeOrder => AnyRef = {
        val encodeValue = encoder.encode(schema)
        var current: SerdeOrder = null
        value => {
          current = value
          if (value.id == "order-1") {
            firstEntered.countDown()
            require(secondStored.await(10, TimeUnit.SECONDS), "Timed out waiting for the second encode")
          } else secondStored.countDown()
          encodeValue(current)
        }
      }
    }
    val serde = new GenericSerde[SerdeOrder]()(using schemaFor, statefulEncoder, decoder)
    val executor = Executors.newFixedThreadPool(2)
    try {
      val first = executor.submit(new Callable[Array[Byte]] {
        override def call(): Array[Byte] = serde.serialize("t", order(1, 1))
      })
      require(firstEntered.await(10, TimeUnit.SECONDS), "Timed out waiting for the first encode")
      val second = executor.submit(new Callable[Array[Byte]] {
        override def call(): Array[Byte] = serde.serialize("t", order(2, 1))
      })
      first.get(30, TimeUnit.SECONDS) shouldBe referenceBinary(order(1, 1))
      second.get(30, TimeUnit.SECONDS) shouldBe referenceBinary(order(2, 1))
    } finally {
      secondStored.countDown()
      executor.shutdownNow()
    }
  }

  it should "keep mutable prepared decoder state separate between overlapping calls" in {
    val firstEntered = new CountDownLatch(1)
    val secondStored = new CountDownLatch(1)
    val statefulDecoder = new Decoder[SerdeOrder] {
      def decode(schema: Schema): Any => SerdeOrder = {
        val decodeValue = decoder.decode(schema)
        var current: SerdeOrder = null
        value => {
          val decoded = decodeValue(value)
          current = decoded
          if (decoded.id == "order-1") {
            firstEntered.countDown()
            require(secondStored.await(10, TimeUnit.SECONDS), "Timed out waiting for the second decode")
          } else secondStored.countDown()
          current
        }
      }
    }
    val serde = new GenericSerde[SerdeOrder]()(using schemaFor, encoder, statefulDecoder)
    val firstBytes = referenceBinary(order(1, 1))
    val secondBytes = referenceBinary(order(2, 1))
    val executor = Executors.newFixedThreadPool(2)
    try {
      val first = executor.submit(new Callable[SerdeOrder] {
        override def call(): SerdeOrder = serde.deserialize("t", firstBytes)
      })
      require(firstEntered.await(10, TimeUnit.SECONDS), "Timed out waiting for the first decode")
      val second = executor.submit(new Callable[SerdeOrder] {
        override def call(): SerdeOrder = serde.deserialize("t", secondBytes)
      })
      same(first.get(30, TimeUnit.SECONDS), order(1, 1)) shouldBe true
      same(second.get(30, TimeUnit.SECONDS), order(2, 1)) shouldBe true
    } finally {
      secondStored.countDown()
      executor.shutdownNow()
    }
  }

  "json and data serdes" should "still round trip with prepared codecs" in {
    for (format <- List(AvroFormat.Json, AvroFormat.Data)) {
      val serde = countingSerde(format)
      preparations(sendOrders(serde))._1 shouldBe 1
    }
  }

  "data serde" should "write the container bytes that Avro itself writes, apart from the random sync marker" in {
    val serde = new GenericSerde[SerdeOrder](AvroFormat.Data)(using schemaFor, encoder, decoder)
    for (lines <- List(0, 3, 200))
      withoutSyncMarker(serde.serialize("t", order(3, lines))) shouldBe withoutSyncMarker(referenceData(order(3, lines)))
  }
}
