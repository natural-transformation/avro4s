package com.sksamuel.avro4s.streams

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.enums.{EnumFixtures, Shirt}
import com.sksamuel.avro4s.record.decoder.SchemaEvolutionTest.{AliasedCustomer, PersonV1, PersonV3}
import org.apache.avro.Schema
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Using

/** Exercise the migration paths with the actual historical writer schema. */
object SchemaMigrationProperties extends Properties("Schema migration") {
  private val old = AvroSchema[PersonV1]
  private val current = new Schema.Parser().parse(AvroSchema[PersonV3].toString)
  private val renamed = new Schema.Parser().parse(AvroSchema[AliasedCustomer].toString)
  private val encoder = Encoder[PersonV1]
  private given Decoder[PersonV3] = Decoder.derived[PersonV3]
  private given Decoder[AliasedCustomer] = Decoder.derived[AliasedCustomer]
  private val records = ToRecord[PersonV1](old)(using encoder)
  private val migrated = FromRecord[PersonV3](current)
  private val names = Gen.oneOf(Gen.alphaNumStr, Gen.oneOf("", "\n", "a\\b", "quote\"", "ありがとう", "🪁"))
  private val people = Gen.choose(1, 8).flatMap(n => Gen.listOfN(n, names.map(PersonV1(_))))

  private def write[T](builder: AvroOutputStreamBuilder[T], values: List[T]): Array[Byte] = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(builder.to(bytes).build())(_.write(values))
    bytes.toByteArray
  }

  property("aliases and added defaults agree across binary, JSON, files and record conversion") =
    forAll(people) { rows =>
      val expected = rows.map(p => PersonV3(p.name, 18))
      val binary = write(AvroOutputStream.binary(old, encoder), rows)
      val json = write(AvroOutputStream.json(old, encoder), rows)
      val data = write(AvroOutputStream.data(old, encoder), rows)
      def read(in: AvroInputStream[PersonV3]) = Using.resource(in)(_.iterator.toList)
      read(AvroInputStream.binary[PersonV3].from(binary).build(old, current)) == expected &&
        read(AvroInputStream.json[PersonV3].from(json).build(old, current)) == expected &&
        read(AvroInputStream.data[PersonV3].from(data).buildWithReaderSchema(current)) == expected &&
        rows.map(p => migrated.from(records.to(p))) == expected
    }

  property("a full record alias and field alias survive schema export together") = forAll(people) { rows =>
    val bytes = write(AvroOutputStream.data(old, encoder), rows)
    Using.resource(AvroInputStream.data[AliasedCustomer].from(bytes).buildWithReaderSchema(renamed)) {
      _.iterator.toList == rows.map(p => AliasedCustomer(p.name))
    }
  }

  property("a malformed JSON suffix yields one failure after the complete values") = forAll(people) { rows =>
    val bytes = write(AvroOutputStream.json(old, encoder), rows) ++ "\n{\"name\":".getBytes(UTF_8)
    Using.resource(AvroInputStream.json[PersonV3].from(bytes).build(old, current)) { in =>
      val results = in.tryIterator.take(rows.size + 2).toList
      results.size == rows.size + 1 && results.last.isFailure &&
        results.init.map(_.toOption) == rows.map(p => Some(PersonV3(p.name)))
    }
  }

  private val historical = EnumFixtures.schemaOf("reordered")
  private val shirts = Gen.choose(1, 12).flatMap(n => Gen.listOfN(n, Gen.oneOf(Shirt.all)))

  property("read positional enum data with the old mapping before rewriting by name") = forAll(shirts) { rows =>
    val bytes = write(AvroOutputStream.binary(historical, EnumFixtures.Derived.encoder), rows)
    val in = AvroInputStream.binary[Shirt](using EnumFixtures.LegacyPositional.decoder)
      .from(bytes).build(historical, historical)
    val recovered = Using.resource(in)(_.iterator.toList)
    val rewritten = write(AvroOutputStream.data(historical, EnumFixtures.ByName.encoder), recovered)
    recovered == rows && EnumFixtures.plainRecords(rewritten)._2.map(EnumFixtures.line) == rows.map(_.line)
  }
}
