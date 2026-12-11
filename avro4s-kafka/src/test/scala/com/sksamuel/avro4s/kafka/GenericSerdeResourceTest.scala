package com.sksamuel.avro4s.kafka

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.IOException
import scala.util.Try

class GenericSerdeResourceTest extends AnyFunSuite with Matchers {
  private val serde = new GenericSerde[String]()

  private final class Input(read: () => String, closeError: Throwable = null) extends AvroInputStream[String] {
    var closes = 0
    def iterator: Iterator[String] = Iterator.single(read())
    def tryIterator: Iterator[Try[String]] = Iterator.single(Try(read()))
    def close(): Unit = {
      closes += 1
      if (closeError != null) throw closeError
    }
  }

  private final class Output(writeValue: String => Unit, closeError: Throwable = null) extends AvroOutputStream[String] {
    var closes = 0
    def write(value: String): Unit = writeValue(value)
    def flush(): Unit = ()
    def fSync(): Unit = ()
    def close(): Unit = {
      closes += 1
      if (closeError != null) throw closeError
    }
  }

  test("serde input ownership closes on successful reads and decoding failures") {
    val ok = new Input(() => "value")
    serde.readStream(ok) shouldBe "value"
    ok.closes shouldBe 1
    val failure = new IllegalArgumentException("decode failed")
    val bad = new Input(() => throw failure)
    intercept[IllegalArgumentException](serde.readStream(bad)) should be theSameInstanceAs failure
    bad.closes shouldBe 1
  }

  test("serde output ownership closes on successful writes and encoding failures") {
    var written = ""
    val ok = new Output(value => written = value)
    serde.writeStream(ok, "value")
    written shouldBe "value"
    ok.closes shouldBe 1
    val failure = new IllegalArgumentException("encode failed")
    val bad = new Output(_ => throw failure)
    intercept[IllegalArgumentException](serde.writeStream(bad, "value")) should be theSameInstanceAs failure
    bad.closes shouldBe 1
  }

  test("close failures are suppressed behind the original read or write failure") {
    val readError = new IllegalArgumentException("read failed")
    val readCloseError = new IOException("input close failed")
    val input = new Input(() => throw readError, readCloseError)
    intercept[IllegalArgumentException](serde.readStream(input)) should be theSameInstanceAs readError
    readError.getSuppressed.toList shouldBe List(readCloseError)
    input.closes shouldBe 1
    val writeError = new IllegalArgumentException("write failed")
    val writeCloseError = new IOException("output close failed")
    val output = new Output(_ => throw writeError, writeCloseError)
    intercept[IllegalArgumentException](serde.writeStream(output, "value")) should be theSameInstanceAs writeError
    writeError.getSuppressed.toList shouldBe List(writeCloseError)
    output.closes shouldBe 1
  }

  test("a close failure after success is reported") {
    val failure = new IOException("close failed")
    intercept[IOException](serde.readStream(new Input(() => "value", failure))) should be theSameInstanceAs failure
    intercept[IOException](serde.writeStream(new Output(_ => (), failure), "value")) should be theSameInstanceAs failure
  }

  test("JSON and data serdes can process the next message after codec failures") {
    val schema = SchemaFor[String]
    for (format <- List(AvroFormat.Json, AvroFormat.Data)) {
      val error = new IllegalArgumentException("invalid value")
      val encoder = new Encoder[String] {
        def encode(actual: Schema): String => AnyRef = value =>
          if (value == "bad-write") throw error else value
      }
      val decoder = new Decoder[String] {
        def decode(actual: Schema): Any => String = value =>
          if (value.toString == "bad-read") throw error else value.toString
      }
      val codec = new GenericSerde[String](format)(using schema, encoder, decoder)
      intercept[IllegalArgumentException](codec.serialize("topic", "bad-write")) should be theSameInstanceAs error
      intercept[IllegalArgumentException](codec.deserialize("topic", codec.serialize("topic", "bad-read"))) should be theSameInstanceAs error
      codec.deserialize("topic", codec.serialize("topic", "ok")) shouldBe "ok"
    }
  }
}
