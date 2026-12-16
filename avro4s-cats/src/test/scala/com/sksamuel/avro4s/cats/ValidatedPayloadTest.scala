package com.sksamuel.avro4s.cats

import _root_.cats.data.{NonEmptyList, Validated, ValidatedNel}
import com.sksamuel.avro4s.*
import org.apache.avro.{LogicalTypes, Schema, SchemaNormalization}
import org.apache.avro.file.DataFileWriter
import org.apache.avro.generic.{GenericData, GenericDatumReader, GenericDatumWriter}
import org.apache.avro.io.DecoderFactory
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.time.{Instant, LocalTime}
import scala.util.Using

object ValidatedPayloadTest {
  enum Size { case Small, Large }
  case class Item(id: Int, size: Size, amount: BigDecimal)
  case class Renamed(id: Int, @AvroAlias("old") size: Size)
  case class Shared(@AvroAlias("old") first: Size, @AvroAlias("old") second: Size)
  case class Ambiguous(@AvroAlias("old") size: Size, @AvroAlias("old") count: Int)
  case class Accepted(id: Int)
  case class Rejected(id: Int)
  case class Defaulted(count: Int = 99)
  type Nested = Validated[String, Defaulted]
}

class ValidatedPayloadTest extends AnyFunSuite with Matchers {
  import ValidatedPayloadTest.*

  private val sizeSchema = AvroSchema[Size]
  private val reversedSize = Schema.createEnum(sizeSchema.getName, null, sizeSchema.getNamespace, java.util.List.of("Large", "Small"))

  private def payload[T: SchemaFor](schema: Schema, index: Int = 1): Schema = {
    val branches = new java.util.ArrayList(AvroSchema[T].getTypes)
    val original = branches.get(index)
    branches.set(index, Schema.createRecord(original.getFullName, null, null, false,
      java.util.List.of(new Schema.Field("value", schema))))
    Schema.createUnion(branches)
  }

  // The expected bytes come from the supplied Avro layout, independently of
  // the Scala reader and writer. Exercise a data file carrying that layout too.
  private def check[T: SchemaFor: Encoder: Decoder](wire: Schema, value: T, bytes: Array[Byte],
                                                   resolve: Boolean = true): Unit = {
    val out = new ByteArrayOutputStream()
    Using.resource(AvroOutputStream.binary(wire, Encoder[T]).to(out).build())(_.write(value))
    out.toByteArray shouldBe bytes
    val raw = new GenericDatumReader[AnyRef](wire).read(null, DecoderFactory.get().binaryDecoder(bytes, null))
    for (decoder <- List(Decoder[T], Decoder[T].strict)) {
      decoder.decode(AvroSchema[T])(raw) shouldBe value
      decoder.decode(wire)(raw) shouldBe value
    }

    val file = new ByteArrayOutputStream()
    Using.resource(new DataFileWriter[AnyRef](new GenericDatumWriter[AnyRef](wire))) { writer =>
      writer.create(wire, file)
      writer.appendEncoded(ByteBuffer.wrap(bytes))
    }
    val input = AvroInputStream.data[T].from(file.toByteArray).build
    Using.resource(input)(_.iterator.toList shouldBe List(value))
    if (resolve) {
      val resolved = AvroInputStream.data[T].from(file.toByteArray).buildWithReaderSchema(AvroSchema[T])
      Using.resource(resolved)(_.iterator.toList shouldBe List(value))
    }
  }

  test("an external enum retains its symbol on both sides, including a non-empty error list") {
    type Result = Validated[String, Size]
    val wire = payload[Result](reversedSize)
    check[Result](wire, Validated.Valid(Size.Small), Array(2, 2))
    check[Result](wire, Validated.Valid(Size.Large), Array(2, 0))
    val errors = payload[ValidatedNel[Size, Int]](Schema.createArray(reversedSize), index = 0)
    check[ValidatedNel[Size, Int]](errors, Validated.Invalid(NonEmptyList.of(Size.Small, Size.Large)),
      Array(0, 4, 2, 0, 0))
  }

  test("a nested record follows the supplied field order, names and scale, and the derived enum order") {
    type Result = Validated[String, Item]
    val decimal = LogicalTypes.decimal(8, 4).addToSchema(Schema.create(Schema.Type.BYTES))
    val item = Schema.createRecord(AvroSchema[Item].getFullName, null, null, false, java.util.List.of(
      new Schema.Field("amount", decimal), new Schema.Field("size", reversedSize), new Schema.Field("id", AvroSchema[Int])))
    val mapped = SchemaFor[Result](payload[Result](item)).withFieldMapper(PascalCase).schema
    // Decimal 12.5000 has unscaled value 125000 (0x01e848), followed by Small at index 1 and id 7.
    check[Result](mapped, Validated.Valid(Item(7, Size.Small, BigDecimal("12.5000"))),
      Array(2, 6, 1, 0xe8.toByte, 0x48, 2, 14), resolve = false)
  }

  // Only Apache Avro supplies the writer schema, enum symbols and data-file bytes.
  private def oldItemFile(mapped: Boolean = false, current: Boolean = false): Array[Byte] = {
    val old = new Schema.Field(if (mapped) "Old" else "old", reversedSize)
    if (mapped) old.addProp("avro4s.originalName", "old")
    val fields = new java.util.ArrayList(java.util.List.of(new Schema.Field("id", Schema.create(Schema.Type.INT)), old))
    if (current) fields.add(new Schema.Field("size", reversedSize))
    val itemSchema = Schema.createRecord("Item", null, "external", false, fields)
    def wrapper(name: String, payload: Schema) = Schema.createRecord(name, null, "external", false,
      java.util.List.of(new Schema.Field("value", payload)))
    val valid = wrapper("ValidWrapper__Item", itemSchema)
    val wire = Schema.createUnion(wrapper("InvalidWrapper__Text", Schema.create(Schema.Type.STRING)), valid)
    val item = new GenericData.Record(itemSchema)
    item.put("id", 7)
    item.put(old.name(), new GenericData.EnumSymbol(reversedSize, "Small"))
    if (current) item.put("size", new GenericData.EnumSymbol(reversedSize, "Large"))
    val record = new GenericData.Record(valid)
    record.put("value", item)
    val out = new ByteArrayOutputStream()
    Using.resource(new DataFileWriter[AnyRef](new GenericDatumWriter[AnyRef](wire))) { writer =>
      writer.create(wire, out)
      writer.append(record)
    }
    out.toByteArray
  }

  private def fromHeader[T: Decoder](bytes: Array[Byte]): T =
    Using.resource(AvroInputStream.data[T].from(bytes).build)(_.iterator.next())

  test("a header-only read keeps the symbol of an aliased field and prefers its current name when present") {
    type Result = Validated[String, Renamed]
    for (mapped <- List(false, true)) {
      fromHeader[Result](oldItemFile(mapped)) shouldBe Validated.Valid(Renamed(7, Size.Small))
      fromHeader[Result](oldItemFile(mapped, current = true)) shouldBe Validated.Valid(Renamed(7, Size.Large))
    }
  }

  test("a shared alias keeps matching schema interpretations and rejects conflicting ones") {
    val bytes = oldItemFile()
    fromHeader[Validated[String, Shared]](bytes) shouldBe Validated.Valid(Shared(Size.Small, Size.Small))
    val error = intercept[Avro4sConfigurationException](fromHeader[Validated[String, Ambiguous]](bytes))
    error.getMessage should include("old")
  }

  test("an inner Either keeps its record name when supplied in reverse order") {
    type Result = Validated[String, Either[Rejected, Accepted]]
    val wire = payload[Result](Schema.createUnion(AvroSchema[Accepted], AvroSchema[Rejected]))
    check[Result](wire, Validated.Valid(Right(Accepted(7))), Array(2, 0, 14))
    check[Result](wire, Validated.Valid(Left(Rejected(8))), Array(2, 2, 16))
  }

  test("an unused temporal alternative does not prevent reading the text of an inner Either") {
    type Result = Validated[Boolean, Either[String, LocalTime]]
    val timestamp = LogicalTypes.timestampMillis().addToSchema(Schema.create(Schema.Type.LONG))
    val wire = payload[Result](Schema.createUnion(AvroSchema[String], timestamp))
    val record = new GenericData.Record(wire.getTypes.get(1))
    val read = Decoder[Result].strict.decode(wire)
    record.put(0, "ok")
    read(record) shouldBe Validated.Valid(Left("ok"))
    record.put(0, 1000L)
    intercept[Avro4sConfigurationException](read(record))
  }

  test("plain bytes and longs use the derived scale and time unit") {
    type Amount = Validated[String, BigDecimal]
    type Time = Validated[String, Instant]
    check[Amount](payload[Amount](Schema.create(Schema.Type.BYTES)), Validated.Valid(BigDecimal("12.50")),
      Array(2, 4, 4, 0xe2.toByte))
    check[Time](payload[Time](AvroSchema[Long]), Validated.Valid(Instant.ofEpochMilli(1000)),
      Array(2, 0xd0.toByte, 0x0f))
  }

  test("a lazy Validated payload retains the decoder's policy with either the original or another schema") {
    val union = AvroSchema[Nested]
    val array = Schema.createArray(union)
    val decoder = Decoder[Seq[Nested]]
    val strict = decoder.strict.decode(array)
    val compatible = decoder.decode(array)
    for (source <- List(union, new Schema.Parser().parse(union.toString))) {
      val wrapper = new GenericData.Record(source.getTypes.get(1))
      val child = new GenericData.Record(wrapper.getSchema.getField("value").schema())
      child.put(0, "bad datum")
      wrapper.put(0, child)
      val lazyValues = strict(LazyList(wrapper))
      compatible(LazyList(wrapper)).head shouldBe Validated.Valid(Defaulted())
      intercept[Avro4sDecodingException](lazyValues.head)
    }
  }

  test("a lazy checked decoder cannot default a nested payload configuration failure") {
    val union = AvroSchema[Nested]
    val wrapper = new GenericData.Record(union.getTypes.get(1))
    val child = new GenericData.Record(wrapper.getSchema.getField("value").schema())
    child.put(0, 7)
    wrapper.put(0, child)
    given Decoder[Int] = new Decoder[Int] {
      def decode(s: Schema): Any => Int = _ => throw new Avro4sConfigurationException("bad codec")
    }
    val decoder = Decoder[Seq[Nested]]
    val array = Schema.createArray(union)
    val checked = decoder.withPolicy(DecodingPolicy.RejectConfigurationErrors).decode(array)
    val pending = checked(LazyList(wrapper))
    decoder.decode(array)(LazyList(wrapper)).head shouldBe Validated.Valid(Defaulted())
    intercept[Avro4sConfigurationException](pending.head)
  }

  test("the supplied mapper can locate wrapper and child fields after the raw record lost its metadata") {
    val mapped = SchemaFor[Nested].withFieldMapper(PascalCase).schema
    val canonical = new Schema.Parser().parse(SchemaNormalization.toParsingForm(mapped))
    val wrapper = new GenericData.Record(canonical.getTypes.get(1))
    val child = new GenericData.Record(wrapper.getSchema.getField("Value").schema())
    child.put("Count", 7)
    wrapper.put("Value", child)
    Decoder[Nested].decode(mapped)(wrapper) shouldBe Validated.Valid(Defaulted(7))
  }

  test("both codecs reject a missing wrapper field during preparation") {
    val ok = AvroSchema[Nested].getTypes.get(0)
    val missing = Schema.createRecord("ValidWrapper__Missing", null, null, false, java.util.List.of[Schema.Field]())
    val bad = Schema.createUnion(ok, missing)
    intercept[Avro4sConfigurationException](Encoder[Nested].encode(bad))
    intercept[Avro4sConfigurationException](Decoder[Nested].decode(bad))
  }

  test("child codecs prepare once per selected side and an incompatible sibling stays unused") {
    type Result = Validated[BigDecimal, Int]
    val wire = payload[Result](AvroSchema[Long], index = 0)
    var writes = 0
    var reads = 0
    given Encoder[Int] = new Encoder[Int] {
      def encode(s: Schema): Int => AnyRef = {
        writes += 1
        Int.box
      }
    }
    given Decoder[Int] = new Decoder[Int] {
      def decode(s: Schema): Any => Int = {
        reads += 1
        _.asInstanceOf[Int]
      }
    }
    val encode = Encoder[Result].encode(wire)
    val decode = Decoder[Result].decode(wire)
    for (i <- 1 to 5) decode(encode(Validated.Valid(i))) shouldBe Validated.Valid(i)
    (writes, reads) shouldBe (1, 1)
    intercept[Avro4sConfigurationException](encode(Validated.Invalid(BigDecimal(1))))
    intercept[Avro4sConfigurationException](decode(new GenericData.Record(wire.getTypes.get(0))))
  }
}
