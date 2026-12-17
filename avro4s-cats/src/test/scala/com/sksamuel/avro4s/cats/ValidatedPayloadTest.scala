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
  enum OtherSize { case Large, Small }
  case class Billing(kind: Size)
  case class Shipping(kind: OtherSize)
  case class Order(billing: Billing, shipping: Shipping)
  case class User(id: Int, name: String)
  case class Customer(id: Int, emailAddress: Option[String], loginCount: Int = 0)
  case class Nick(value: Option[String])
  case class Member(id: Int, nick: Nick)
  case class Note(text: String, lang: String)
  case class Page(id: Int, note: Note = Note("none", "en"))
  case class Item(id: Int, size: Size, amount: BigDecimal)
  case class Renamed(id: Int, @AvroAlias("old") size: Size)
  case class Shared(@AvroAlias("old") first: Size, @AvroAlias("old") second: Size)
  case class OptionalCopy(@AvroAlias("old") first: Size, @AvroAlias("old") second: Option[Size])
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
    checkReads(wire, value, bytes, resolve)
  }

  private def dataFile(wire: Schema, bytes: Array[Byte]): Array[Byte] = {
    val file = new ByteArrayOutputStream()
    Using.resource(new DataFileWriter[AnyRef](new GenericDatumWriter[AnyRef](wire))) { writer =>
      writer.create(wire, file)
      writer.appendEncoded(ByteBuffer.wrap(bytes))
    }
    file.toByteArray
  }

  private def checkReads[T: SchemaFor: Decoder](wire: Schema, value: T, bytes: Array[Byte],
                                               resolve: Boolean = true): Unit = {
    val raw = new GenericDatumReader[AnyRef](wire).read(null, DecoderFactory.get().binaryDecoder(bytes, null))
    val file = dataFile(wire, bytes)
    for (decoder <- List(Decoder[T], Decoder[T].strict)) {
      decoder.decode(AvroSchema[T])(raw) shouldBe value
      decoder.decode(wire)(raw) shouldBe value
      val input = AvroInputStream.data[T](using decoder).from(file).build
      Using.resource(input)(_.iterator.toList shouldBe List(value))
    }
    if (resolve) {
      val resolved = AvroInputStream.data[T].from(file).buildWithReaderSchema(AvroSchema[T])
      Using.resource(resolved)(_.iterator.toList shouldBe List(value))
    }
  }

  test("external snake-case fields retain their values and wire order without avro4s metadata") {
    type Result = Validated[String, Customer]
    given SchemaFor[Customer] = SchemaFor.derived[Customer].withFieldMapper(SnakeCase)
    val customer = Schema.createRecord(AvroSchema[Customer].getFullName, null, null, false, java.util.List.of(
      new Schema.Field("login_count", AvroSchema[Int]), new Schema.Field("email_address", AvroSchema[Option[String]]),
      new Schema.Field("id", AvroSchema[Int])))
    check[Result](payload[Result](customer), Validated.Valid(Customer(1, Some("ann"), 42)),
      Array(2, 84, 2, 6, 97, 110, 110, 2))
    customer.getField("email_address").getProp("avro4s.originalName") shouldBe null
  }

  test("a missing custom nullable field receives null through its own decoder") {
    type Result = Validated[String, Member]
    given SchemaFor[Nick] = SchemaFor[Option[String]].forType[Nick]
    given Decoder[Nick] = new Decoder[Nick] {
      def decode(schema: Schema): Any => Nick = value => Nick(Option(value).map(_.toString))
    }
    val member = Schema.createRecord("Member", null, "wire", false, java.util.List.of(new Schema.Field("id", AvroSchema[Int])))
    checkReads[Result](payload[Result](member), Validated.Valid(Member(1, Nick(None))), Array(2, 2), resolve = false)
  }

  test("an incomplete nested payload uses the enclosing default in compatible mode and fails in strict mode") {
    type Result = Validated[String, Page]
    val note = Schema.createRecord("Note", null, "wire", false, java.util.List.of(new Schema.Field("text", AvroSchema[String])))
    val page = Schema.createRecord("Page", null, "wire", false, java.util.List.of(
      new Schema.Field("id", AvroSchema[Int]), new Schema.Field("note", note)))
    val file = dataFile(payload[Result](page), Array(2, 2, 6, 97, 110, 110))
    fromHeader[Result](file) shouldBe Validated.Valid(Page(1))
    val error = intercept[Avro4sDecodingException](fromHeader[Result](file)(using Decoder[Result].strict))
    error.getMessage should include("lang")
  }

  test("a written null default does not invalidate a present field that is required today") {
    type Result = Validated[String, User]
    val user = Schema.createRecord(AvroSchema[User].getFullName, null, null, false, java.util.List.of(
      new Schema.Field("id", AvroSchema[Int]),
      new Schema.Field("name", AvroSchema[Option[String]], null, Schema.Field.NULL_DEFAULT_VALUE)))
    val wire = payload[Result](user)
    val value: Result = Validated.Valid(User(7, "ann"))
    val bytes = Array[Byte](2, 14, 2, 6, 97, 110, 110)
    checkReads(wire, value, bytes)
    checkReads(Schema.createArray(wire), List(value), Array[Byte](2) ++ bytes ++ Array[Byte](0), resolve = false)
  }

  test("a reused wire record preserves the enum order of each Scala type on both paths") {
    type Result = Validated[String, Order]
    val address = Schema.createRecord("Address", null, "wire", false,
      java.util.List.of(new Schema.Field("kind", reversedSize)))
    val order = Schema.createRecord(AvroSchema[Order].getFullName, null, null, false,
      java.util.List.of(new Schema.Field("billing", address), new Schema.Field("shipping", address)))
    // Both values are Small at wire index 1, despite opposite Scala ordinals.
    val value: Result = Validated.Valid(Order(Billing(Size.Small), Shipping(OtherSize.Small)))
    check(payload[Result](order), value, Array(2, 2, 2), resolve = false)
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

  test("each parameter independently decodes a shared old name, including mapped names") {
    for (mapped <- List(false, true)) {
      val bytes = oldItemFile(mapped)
      fromHeader[Validated[String, Shared]](bytes) shouldBe Validated.Valid(Shared(Size.Small, Size.Small))
      fromHeader[Validated[String, OptionalCopy]](bytes) shouldBe Validated.Valid(OptionalCopy(Size.Small, Some(Size.Small)))
      val error = intercept[Avro4sDecodingException](fromHeader[Validated[String, Ambiguous]](bytes))
      error.getMessage should include("INT")
    }
  }

  test("writing can use a single alias but cannot choose between two source values") {
    type Result = Validated[String, Renamed]
    val old = Schema.createRecord("Item", null, "wire", false, java.util.List.of(
      new Schema.Field("old", reversedSize), new Schema.Field("id", AvroSchema[Int])))
    check[Result](payload[Result](old), Validated.Valid(Renamed(7, Size.Small)), Array(2, 2, 14), resolve = false)

    type Conflict = Validated[String, Shared]
    val single = Schema.createRecord("Single", null, "wire", false, java.util.List.of(new Schema.Field("old", reversedSize)))
    val error = intercept[Avro4sConfigurationException] {
      Encoder[Conflict].encode(payload[Conflict](single))(Validated.Valid(Shared(Size.Small, Size.Large)))
    }
    error.getMessage should include("old")
  }

  test("writes nullable payloads in either order and present optional values to required fields") {
    type Required = Validated[String, String]
    type Optional = Validated[String, Option[String]]
    val text = AvroSchema[String]
    val nil = Schema.create(Schema.Type.NULL)
    check[Required](payload[Required](Schema.createUnion(nil, text)), Validated.Valid("a"), Array(2, 2, 2, 97))
    check[Required](payload[Required](Schema.createUnion(text, nil)), Validated.Valid("a"), Array(2, 0, 2, 97))
    check[Optional](payload[Optional](Schema.createUnion(nil, text)), Validated.Valid(None), Array(2, 0))
    check[Optional](payload[Optional](Schema.createUnion(text, nil)), Validated.Valid(None), Array(2, 2))
    val wire = payload[Optional](text)
    check[Optional](wire, Validated.Valid(Some("a")), Array(2, 2, 97))
    intercept[Avro4sEncodingException](Encoder[Optional].encode(wire)(Validated.Valid(None)))
  }

  test("a required payload selects its own branch in singleton and larger unions") {
    type Text = Validated[String, String]
    val text = AvroSchema[String]
    val int = AvroSchema[Int]
    val nil = Schema.create(Schema.Type.NULL)
    check[Text](payload[Text](Schema.createUnion(text)), Validated.Valid("a"), Array(2, 0, 2, 97))
    check[Text](payload[Text](Schema.createUnion(text, int)), Validated.Valid("a"), Array(2, 0, 2, 97))
    check[Text](payload[Text](Schema.createUnion(nil, text, int)), Validated.Valid("a"), Array(2, 2, 2, 97))

    type Result = Validated[String, Accepted]
    val choices = Schema.createUnion(AvroSchema[Rejected], AvroSchema[Accepted])
    val value: Result = Validated.Valid(Accepted(7))
    check(payload[Result](choices), value, Array(2, 2, 14), resolve = false)
    val foreign = Schema.createRecord("Accepted", null, "foreign", false, java.util.List.of(new Schema.Field("id", int)))
    val missing = Schema.createUnion(AvroSchema[Rejected], foreign)
    intercept[Avro4sConfigurationException](Encoder[Result].encode(payload[Result](missing))(value))
  }

  test("a single nullable branch keeps its external name and the Scala enum symbol") {
    val external = Schema.createEnum("Size", null, "wire", java.util.List.of("Large", "Small"))
    val nil = Schema.create(Schema.Type.NULL)
    val size = Schema.createUnion(nil, external)
    type Required = Validated[String, Size]
    type Optional = Validated[String, Option[Size]]
    check[Required](payload[Required](size), Validated.Valid(Size.Small), Array(2, 2, 2), resolve = false)
    check[Optional](payload[Optional](size), Validated.Valid(Some(Size.Small)), Array(2, 2, 2), resolve = false)

    type Wrapped = Validated[String, Option[Billing]]
    val address = Schema.createRecord("Address", null, "wire", false, java.util.List.of(new Schema.Field("kind", size)))
    check[Wrapped](payload[Wrapped](Schema.createUnion(address, nil)), Validated.Valid(Some(Billing(Size.Small))),
      Array(2, 0, 2, 2), resolve = false)
  }

  test("required and optional decimals prefer a unique annotated branch over bare bytes") {
    type Result = Validated[String, BigDecimal]
    val nil = Schema.create(Schema.Type.NULL)
    val decimal = LogicalTypes.decimal(8, 4).addToSchema(Schema.create(Schema.Type.BYTES))
    val value: Result = Validated.Valid(BigDecimal("12.3456"))
    check(payload[Result](Schema.createUnion(nil, decimal)), value, Array(2, 2, 6, 1, 0xe2.toByte, 0x40), resolve = false)
    val fixed = LogicalTypes.decimal(8, 4).addToSchema(Schema.createFixed("Amount", null, "wire", 4))
    val mixed = Schema.createUnion(nil, Schema.create(Schema.Type.BYTES), fixed)
    val expected = Array[Byte](2, 4, 0, 1, 0xe2.toByte, 0x40)
    check(payload[Result](mixed), value, expected, resolve = false)
    type Optional = Validated[String, Option[BigDecimal]]
    check[Optional](payload[Optional](mixed), Validated.Valid(Some(BigDecimal("12.3456"))), expected, resolve = false)
    val other = LogicalTypes.decimal(8, 3).addToSchema(Schema.createFixed("Other", null, "wire", 4))
    val ambiguous = Schema.createUnion(nil, fixed, other)
    intercept[Avro4sConfigurationException](Encoder[Result].encode(payload[Result](ambiguous))(value))
    val plain = Schema.createUnion(nil, AvroSchema[String], Schema.create(Schema.Type.BYTES))
    check[Optional](payload[Optional](plain), Validated.Valid(Some(BigDecimal("1.23"))),
      Array(2, 4, 2, 123), resolve = false)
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

  test("nested Validated wrappers find both mapped branches in canonical records") {
    type Result = Validated[Boolean, Validated[String, Int]]
    val mapped = SchemaFor[Result].withFieldMapper(PascalCase).schema
    val canonical = new Schema.Parser().parse(SchemaNormalization.toParsingForm(mapped))
    val reader = new GenericDatumReader[AnyRef](canonical)
    def raw(bytes: Byte*) = reader.read(null, DecoderFactory.get().binaryDecoder(bytes.toArray, null))
    for (decoder <- List(Decoder[Result], Decoder[Result].strict)) {
      val read = decoder.decode(mapped)
      read(raw(2, 2, 14)) shouldBe Validated.Valid(Validated.Valid(7))
      read(raw(2, 0, 2, 97)) shouldBe Validated.Valid(Validated.Invalid("a"))
    }
  }

  test("wrapper names take priority over aliases and competing aliases are rejected") {
    type Result = Validated[String, Int]
    val mapped = SchemaFor[Result].withFieldMapper(PascalCase).schema
    val valid = mapped.getTypes.get(1)
    valid.getField("Value").addAlias("old")
    valid.getField("Value").addAlias("older")
    val decode = Decoder[Result].decode(mapped)
    def read(names: String*): Result = {
      val fields = names.map(name => new Schema.Field(name, AvroSchema[Int]))
      val raw = new GenericData.Record(Schema.createRecord(valid.getFullName, null, null, false, java.util.List.of(fields*)))
      names.indices.foreach(i => raw.put(i, i))
      decode(raw)
    }
    read("old", "older", "Value", "value") shouldBe Validated.Valid(3)
    read("old", "older", "Value") shouldBe Validated.Valid(2)
    intercept[Avro4sConfigurationException](read("old", "older")).getMessage should include("Ambiguous")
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
