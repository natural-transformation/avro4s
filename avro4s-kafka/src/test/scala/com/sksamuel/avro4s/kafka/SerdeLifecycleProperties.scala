package com.sksamuel.avro4s.kafka

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll

import java.io.IOException
import scala.util.Try

object SerdeLifecycleProperties extends Properties("Kafka serde lifecycle") {
  private val formats = Gen.oneOf(AvroFormat.Binary, AvroFormat.Data, AvroFormat.Json)

  property("tombstones, failures and valid messages remain independent on a reused serde") =
    forAll(formats, Gen.listOf(Gen.choose(0, 3)), Gen.alphaNumStr) { (format, actions, topic) =>
      val writeError = new IllegalArgumentException("write")
      val readError = new IllegalArgumentException("read")
      val encoder = new Encoder[String] {
        def encode(s: Schema): String => AnyRef = value => if (value == "reject") throw writeError else value
      }
      val decoder = new Decoder[String] {
        def decode(s: Schema): Any => String = input => if (input.toString == "fail") throw readError else input.toString
      }
      val serde = new GenericSerde[String](format)(using SchemaFor[String], encoder, decoder)
      def send(value: String): String = serde.deserialize(topic, serde.serialize(topic, value))
      try {
        (actions.take(12) :+ 3).zipWithIndex.forall {
          case (0, _) => serde.serialize(topic, null) == null && serde.deserialize(topic, null) == null
          case (1, _) => Try(serde.serialize(topic, "reject")).failed.toOption.contains(writeError)
          case (2, _) => Try(send("fail")).failed.toOption.contains(readError)
          case (_, i) =>
            val value = s"漢字-\n-$topic-$i"
            send(value) == value
        }
      } finally serde.close()
    }

  property("each operation closes exactly once and keeps primary and suppressed errors in order") =
    forAll { (reading: Boolean, failOperation: Boolean, failClose: Boolean, value: String) =>
      val serde = new GenericSerde[String]()
      val primary = new IllegalStateException("codec")
      val cleanup = new IOException("close")
      var events = List.empty[String]
      def process(item: String): String = {
        events = events :+ "value"
        if (failOperation) throw primary
        item
      }
      def finish(): Unit = {
        events = events :+ "close"
        if (failClose) throw cleanup
      }
      val outcome = Try {
        if (reading) serde.readStream(new AvroInputStream[String] {
          def iterator: Iterator[String] = Iterator.single(value).map(process)
          def tryIterator: Iterator[Try[String]] = iterator.map(v => Try(v))
          def close(): Unit = finish()
        })
        else {
          var written = ""
          serde.writeStream(new AvroOutputStream[String] {
            def write(item: String): Unit = written = process(item)
            def flush(): Unit = ()
            def fSync(): Unit = ()
            def close(): Unit = finish()
          }, value)
          written
        }
      }
      events == List("value", "close") &&
        (if (failOperation) outcome.failed.toOption.contains(primary) &&
          primary.getSuppressed.toList == (if (failClose) List(cleanup) else Nil)
        else if (failClose) outcome.failed.toOption.contains(cleanup)
        else outcome.toOption.contains(value))
    }
}
