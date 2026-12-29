package benchmarks.performance

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.kafka.GenericSerde
import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import java.lang.management.ManagementFactory
import java.util.zip.CRC32

/** Standalone end-to-end trial. Each operation processes all 64 distinct records. */
object BatchTrial {
  case class Embedding(id: Long, values: Array[Float])
  case class WithTail(id: Long, values: Array[Float], timestamp: Long, active: Boolean)
  case class Samples(id: Long, values: Array[Double])

  private val allocations = ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
  @volatile private var result: AnyRef = _

  def main(args: Array[String]): Unit = {
    val size = args(1).toInt
    val random = new scala.util.Random(7)
    args(0) match {
      case "float" | "restored" | "primed" =>
        run(Array.tabulate(64)(i => Embedding(123456789L + i, Array.fill(size)(random.nextFloat() - 0.5f))),
          (a, b) => a.id == b.id && a.values.sameElements(b.values), serdeMode = args(0))
      case "tail" =>
        run(Array.tabulate(64)(i => WithTail(123456789L + i, Array.fill(size)(random.nextFloat() - 0.5f),
          1700000000000L + i, i % 2 == 0)), (a, b) => a.id == b.id && a.values.sameElements(b.values) &&
          a.timestamp == b.timestamp && a.active == b.active)
      case "double" =>
        run(Array.tabulate(64)(i => Samples(987654321L + i, Array.fill(size)(random.nextGaussian()))),
          (a, b) => a.id == b.id && a.values.sameElements(b.values))
      case "order" =>
        import DomainFixtures.*
        run(StreamFixtures.batch.toArray, _ == _)(using orderSchemaFor, orderEncoder, orderDecoder)
    }
  }

  private def run[T >: Null <: AnyRef : SchemaFor : Encoder : Decoder](records: Array[T], equal: (T, T) => Boolean,
                                                                      serdeMode: String = "fresh"): Unit = {
    val original = new GenericSerde[T]()
    // Only the Kafka measurements use the restored serde. The binary stream is a control.
    val serde = if (serdeMode == "restored" || serdeMode == "primed") {
      if (serdeMode == "primed") {
        val first = original.serialize("trial", records.head)
        require(equal(records.head, original.deserialize("trial", first)))
      }
      val saved = new ByteArrayOutputStream()
      val out = new ObjectOutputStream(saved)
      out.writeObject(original)
      out.close()
      val in = new ObjectInputStream(new ByteArrayInputStream(saved.toByteArray))
      try in.readObject().asInstanceOf[GenericSerde[T]] finally in.close()
    } else original
    val schema = serde.schema
    val output = new ByteArrayOutputStream()
    def write(): Array[Byte] = {
      output.reset()
      val out = AvroOutputStream.binary(schema, Encoder[T]).to(output).build()
      try records.foreach(out.write(_)) finally out.close()
      output.toByteArray
    }
    val bytes = write()
    val messages = records.map(serde.serialize("trial", _))
    val crc = new CRC32()
    crc.update(bytes)
    require(messages.flatten.sameElements(bytes))
    def read(data: Array[Byte], verify: Boolean): Unit = {
      val in = AvroInputStream.binary[T].from(data).build(schema, schema)
      try {
        val it = in.iterator
        var i = 0
        while (it.hasNext) {
          val value = it.next()
          if (verify) require(equal(records(i), value))
          result = value
          i += 1
        }
        require(i == records.length)
      } finally in.close()
    }
    read(bytes, true)
    records.indices.foreach(i => require(equal(records(i), serde.deserialize("trial", messages(i)))))
    println(s"bytes=${bytes.length},crc32=${crc.getValue}")
    measure("binary-round-trip") { read(write(), false) }
    measure("kafka-write") { records.foreach(r => result = serde.serialize("trial", r)) }
    measure("kafka-read") { messages.foreach(b => result = serde.deserialize("trial", b)) }
  }

  private def measure(name: String)(batch: => Unit): Unit = {
    for (iteration <- -3 to 5) {
      val initial = allocations.getCurrentThreadAllocatedBytes
      val start = System.nanoTime()
      var end = start
      var count = 0
      while (end - start < 200000000L) {
        batch
        count += 64
        end = System.nanoTime()
      }
      val allocated = allocations.getCurrentThreadAllocatedBytes - initial
      if (iteration > 0) println(s"$name,$iteration,$count,${end - start},$allocated")
    }
  }
}
