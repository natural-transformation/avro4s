package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.SingleSubtypeModel.{Created, Event}
import org.apache.avro.Schema

import scala.util.Using

// The examples of docs/codec-migration.md, "Upgrading from 5.1.0 or earlier". They are compiled
// here, because a pull request that only changes documents runs no tests. Keep both the same.

/** Supplies the layout of 5.1.0. The derived codecs accept it, so the schema is all it takes. */
object UnionEvent {
  given SchemaFor[Event] = SchemaFor[Event](Schema.createUnion(SchemaFor.derived[Event].schema))
}

/** Pins the layout of 5.1.0 with the codecs of 5.2.0 to 5.5.0, which do not accept it. */
object PinnedEvent {
  private val record = SchemaFor.derived[Event].schema
  private val recordEncoder = Encoder.derived[Event]
  private val recordDecoder = Decoder.derived[Event]

  private def branchOf(s: Schema): Schema =
    if (s != null && s.isUnion && s.getTypes.size == 1) {
      val branch = s.getTypes.get(0)
      if (branch.getType == Schema.Type.RECORD && branch.getFullName == record.getFullName)
        branch
      else s
    } else s

  given SchemaFor[Event] = SchemaFor[Event](Schema.createUnion(record))
  given Encoder[Event] = new Encoder[Event] {
    override def encode(s: Schema): Event => AnyRef = recordEncoder.encode(branchOf(s))
  }
  given Decoder[Event] = new Decoder[Event] {
    override def decode(s: Schema): Any => Event = recordDecoder.decode(branchOf(s))
  }
}

object LegacyEventIO {
  import UnionEvent.given

  val schema = AvroSchema[Event]
  def output = AvroOutputStream.binary[Event]
  def readOne(bytes: Array[Byte]): Event =
    Using.resource(AvroInputStream.binary[Event].from(bytes).build(schema, schema))(
      _.iterator.next()
    )
}
