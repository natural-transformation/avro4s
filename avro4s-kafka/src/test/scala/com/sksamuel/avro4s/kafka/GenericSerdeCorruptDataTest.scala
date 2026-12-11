package com.sksamuel.avro4s.kafka

import com.sksamuel.avro4s.{AvroFormat, Decoder, Encoder, SchemaFor}
import org.apache.avro.AvroRuntimeException
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

object GenericSerdeCorruptDataTest {
  final case class Row(id: Int, text: String)
  val schemaFor: SchemaFor[Row] = SchemaFor[Row]
  val encoder: Encoder[Row] = Encoder[Row]
  val decoder: Decoder[Row] = Decoder[Row]
}

class GenericSerdeCorruptDataTest extends AnyFlatSpec with Matchers {
  import GenericSerdeCorruptDataTest.*

  "data serde" should "name the cause when a message is cut off" in {
    val serde = new GenericSerde[Row](AvroFormat.Data)(using schemaFor, encoder, decoder)
    val message = serde.serialize("topic", Row(1, "x" * 40))
    for (missing <- List(1, 10, 30)) withClue(s"$missing bytes are missing: ") {
      val error = intercept[AvroRuntimeException](serde.deserialize("topic", message.dropRight(missing)))
      error.getMessage should include("corrupted or truncated")
    }
  }
}
