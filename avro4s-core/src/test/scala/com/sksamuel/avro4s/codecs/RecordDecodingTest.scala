package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.decoders.{RecordConstruction, RecordDecoder}
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.{GenericData, IndexedRecord}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, ObjectInputStream, ObjectOutputStream}
import scala.collection.mutable.ListBuffer
import scala.util.Using

object RecordDecodingTest {
  case class Three(a: Int, b: Int, c: Int)
  case class Generic[A](first: A, second: Int)
  case class WithDefault(a: Int, b: Int = 99, c: Int)
  case class Mixed(i: Int, l: Long, f: Float, d: Double, flag: Boolean, s: String)
  case class Widened(i: Int, l: Long)
  case class Wide25(f01: Int, f02: Int, f03: Int, f04: Int, f05: Int,
                    f06: Int, f07: Int, f08: Int, f09: Int, f10: Int,
                    f11: Int, f12: Int, f13: Int, f14: Int, f15: Int,
                    f16: Int, f17: Int, f18: Int, f19: Int, f20: Int,
                    f21: Int, f22: Int, f23: Int, f24: Int, f25: Int)
  case class Evolved(first: Int, second: String, added: Int = 7)
  case class Annotated(@AvroName("wire") value: Int,
                       @AvroTransient keep: Option[String],
                       other: Int,
                       @AvroTransient(useDefault = true) local: Int = 42)

  /** Records which raw values the field decoders saw, in order. Fails on the value 666. */
  final class RecordingIntDecoder extends Decoder[Int] {
    val seen: ListBuffer[Any] = ListBuffer.empty
    def decode(schema: Schema): Any => Int = { value =>
      seen += value
      if (value == 666) throw new IllegalStateException("boom")
      value.asInstanceOf[Int]
    }
  }

  def recordOf(schema: Schema, values: Any*): GenericData.Record = {
    val record = new GenericData.Record(schema)
    values.zipWithIndex.foreach { case (v, i) => record.put(i, v) }
    record
  }

  def roundTrip[A](value: A): A = {
    val bytes = new ByteArrayOutputStream()
    Using.resource(new ObjectOutputStream(bytes))(_.writeObject(value))
    Using.resource(new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray))) {
      _.readObject().asInstanceOf[A]
    }
  }
}

class RecordDecodingTest extends AnyFunSuite with Matchers {
  import RecordDecodingTest.*

  private def schemaOf(tpe: Schema.Type): Schema = Schema.create(tpe)

  // ---- primitive decoders ----

  test("prepared Int, Long, Float and Double decoders hand back the incoming box") {
    val int = java.lang.Integer.valueOf(100001)
    val long = java.lang.Long.valueOf(100002L)
    val float = java.lang.Float.valueOf(1.5f)
    val double = java.lang.Double.valueOf(2.5d)
    Decoder[Int].decode(schemaOf(Schema.Type.INT)).asInstanceOf[Any => AnyRef](int) should be theSameInstanceAs int
    Decoder[Long].decode(schemaOf(Schema.Type.LONG)).asInstanceOf[Any => AnyRef](long) should be theSameInstanceAs long
    Decoder[Float].decode(schemaOf(Schema.Type.FLOAT)).asInstanceOf[Any => AnyRef](float) should be theSameInstanceAs float
    Decoder[Double].decode(schemaOf(Schema.Type.DOUBLE)).asInstanceOf[Any => AnyRef](double) should be theSameInstanceAs double
  }

  test("prepared primitive decoders keep their widening conversions") {
    val int = Decoder[Int].decode(schemaOf(Schema.Type.INT))
    int(java.lang.Byte.valueOf(7.toByte)) shouldBe 7
    int(java.lang.Short.valueOf(300.toShort)) shouldBe 300
    int(java.lang.Integer.valueOf(-5)) shouldBe -5
    val long = Decoder[Long].decode(schemaOf(Schema.Type.LONG))
    long(java.lang.Byte.valueOf(7.toByte)) shouldBe 7L
    long(java.lang.Short.valueOf(300.toShort)) shouldBe 300L
    long(java.lang.Integer.valueOf(100001)) shouldBe 100001L
    long(java.lang.Long.valueOf(Long.MaxValue)) shouldBe Long.MaxValue
    Decoder[Float].decode(schemaOf(Schema.Type.FLOAT))(java.lang.Float.valueOf(0.25f)) shouldBe 0.25f
    Decoder[Double].decode(schemaOf(Schema.Type.DOUBLE))(java.lang.Double.valueOf(0.5d)) shouldBe 0.5d
  }

  // Scala's == treats Byte 7 and Int 7 as equal, so the test above does not see the class of the
  // result. The callers do: they unbox it as an Integer or a Long.
  test("prepared primitive decoders widen to a box of their own type") {
    val int = Decoder[Int].decode(schemaOf(Schema.Type.INT)).asInstanceOf[Any => AnyRef]
    int(java.lang.Byte.valueOf(7.toByte)) shouldBe a[java.lang.Integer]
    int(java.lang.Short.valueOf(300.toShort)) shouldBe a[java.lang.Integer]
    val long = Decoder[Long].decode(schemaOf(Schema.Type.LONG)).asInstanceOf[Any => AnyRef]
    long(java.lang.Byte.valueOf(7.toByte)) shouldBe a[java.lang.Long]
    long(java.lang.Short.valueOf(300.toShort)) shouldBe a[java.lang.Long]
    long(java.lang.Integer.valueOf(100001)) shouldBe a[java.lang.Long]
  }

  test("records whose fields hold narrower boxes decode") {
    val schema = AvroSchema[Widened]
    val decode = Decoder[Widened].decode(schema)
    decode(recordOf(schema, 7.toByte, 300.toShort)) shouldBe Widened(7, 300L)
    decode(recordOf(schema, 300.toShort, 100001)) shouldBe Widened(300, 100001L)
  }

  test("prepared primitive decoders keep their exceptions for unsupported inputs") {
    val int = Decoder[Int].decode(schemaOf(Schema.Type.INT))
    intercept[Avro4sDecodingException](int(java.lang.Long.valueOf(1L)))
    intercept[Avro4sDecodingException](int(null))
    intercept[Avro4sDecodingException](int("1"))
    val long = Decoder[Long].decode(schemaOf(Schema.Type.LONG))
    intercept[Avro4sDecodingException](long(java.lang.Double.valueOf(1d)))
    intercept[Avro4sDecodingException](long(null))
    val float = Decoder[Float].decode(schemaOf(Schema.Type.FLOAT))
    intercept[MatchError](float(java.lang.Double.valueOf(1d)))
    intercept[MatchError](float(null))
    val double = Decoder[Double].decode(schemaOf(Schema.Type.DOUBLE))
    intercept[MatchError](double(java.lang.Float.valueOf(1f)))
    intercept[MatchError](double(null))
  }

  test("records with every boxed primitive decode to the same values") {
    val schema = AvroSchema[Mixed]
    val decode = Decoder[Mixed].decode(schema)
    val value = Mixed(100001, 100002L, 1.5f, 2.5d, true, "x")
    decode(Encoder[Mixed].encode(schema)(value)) shouldBe value
  }

  // ---- record construction ----

  test("derived record decoders construct through the case class mirror") {
    Decoder[Three].asInstanceOf[RecordDecoder[Three]].constructsThroughMirror shouldBe true
  }

  test("fields are decoded once each, in field order") {
    given recorder: RecordingIntDecoder = new RecordingIntDecoder
    val schema = AvroSchema[Three]
    val decode = Decoder[Three].decode(schema)
    decode(recordOf(schema, 1, 2, 3)) shouldBe Three(1, 2, 3)
    recorder.seen.toList shouldBe List(1, 2, 3)
  }

  test("the first failing field throws its own exception and stops decoding") {
    given recorder: RecordingIntDecoder = new RecordingIntDecoder
    val schema = AvroSchema[Three]
    val decode = Decoder[Three].decode(schema)
    val thrown = intercept[IllegalStateException](decode(recordOf(schema, 1, 666, 3)))
    thrown.getMessage shouldBe "boom"
    recorder.seen.toList shouldBe List(1, 666)
  }

  test("a failing field with a default value falls back to the default") {
    given recorder: RecordingIntDecoder = new RecordingIntDecoder
    val schema = AvroSchema[WithDefault]
    val decode = Decoder[WithDefault].decode(schema)
    decode(recordOf(schema, 1, 666, 3)) shouldBe WithDefault(1, 99, 3)
    recorder.seen.toList shouldBe List(1, 666, 3)
  }

  test("generic case classes decode once per field, in order") {
    given recorder: RecordingIntDecoder = new RecordingIntDecoder
    val schema = AvroSchema[Generic[Int]]
    val decode = Decoder[Generic[Int]].decode(schema)
    decode(recordOf(schema, 5, 6)) shouldBe Generic(5, 6)
    recorder.seen.toList shouldBe List(5, 6)
  }

  test("case classes above 22 fields decode once per field, in order") {
    given recorder: RecordingIntDecoder = new RecordingIntDecoder
    val schema = AvroSchema[Wide25]
    val decode = Decoder[Wide25].decode(schema)
    val values = (1 to 25).toList
    val decoded = decode(recordOf(schema, values*))
    decoded.productIterator.toList shouldBe values
    recorder.seen.toList shouldBe values
  }

  test("records from an older writer schema use name lookup and defaults") {
    val schema = AvroSchema[Evolved]
    val olderSchema = SchemaBuilder.record(schema.getName).namespace(schema.getNamespace)
      .fields().requiredString("second").requiredInt("first").endRecord()
    val decode = Decoder[Evolved].decode(schema)
    val older = recordOf(olderSchema, "bravo", 1001)
    val current = recordOf(schema, 2002, "charlie", 3)
    for (_ <- 1 to 2) {
      decode(older) shouldBe Evolved(1001, "bravo", 7)
      decode(current) shouldBe Evolved(2002, "charlie", 3)
    }
  }

  test("derived decoders and prepared functions survive Java serialization") {
    val schema = AvroSchema[Three]
    val decoder = Decoder[Three]
    roundTrip(decoder).decode(schema)(recordOf(schema, 1, 2, 3)) shouldBe Three(1, 2, 3)
    val prepared = decoder.decode(schema)
    prepared(recordOf(schema, 4, 5, 6)) shouldBe Three(4, 5, 6)
    val restored = roundTrip(prepared)
    restored(recordOf(schema, 7, 8, 9)) shouldBe Three(7, 8, 9)
    roundTrip(decoder).asInstanceOf[RecordDecoder[Three]].constructsThroughMirror shouldBe true
  }

  test("decoders built from a hand-written CaseClass fall back to rawConstruct") {
    val schema = AvroSchema[Three]
    def param(name: String, idx: Int) = magnolia1.CaseClass.Param[Decoder, Three, Int](
      name, idx, false, magnolia1.CallByNeed(Decoder[Int]), magnolia1.CallByNeed(None),
      IArray.empty[Any], IArray.empty[Any], IArray.empty[Any])
    val ctx = new magnolia1.CaseClass[Decoder, Three](
      magnolia1.TypeInfo("com.sksamuel.avro4s.codecs.RecordDecodingTest", "Three", Nil),
      false, false, IArray(param("a", 0), param("b", 1), param("c", 2)),
      IArray.empty[Any], IArray.empty[Any], IArray.empty[Any]) {
      def construct[PType: scala.reflect.ClassTag](makeParam: Param => PType): Three = ???
      def constructMonadic[M[_]: magnolia1.Monadic, PType: scala.reflect.ClassTag](make: Param => M[PType]): M[Three] = ???
      def constructEither[Err, PType: scala.reflect.ClassTag](makeParam: Param => Either[Err, PType]): Either[List[Err], Three] = ???
      def rawConstruct(fieldValues: Seq[Any]): Three =
        Three(fieldValues(0).asInstanceOf[Int], fieldValues(1).asInstanceOf[Int], fieldValues(2).asInstanceOf[Int])
    }
    RecordConstruction.mirrorOf(ctx) shouldBe null
    val decoder = new RecordDecoder(ctx)
    decoder.constructsThroughMirror shouldBe false
    decoder.decode(schema)(recordOf(schema, 1, 2, 3)) shouldBe Three(1, 2, 3)
  }

  // ---- preparation ----

  test("preparation finds renamed fields by their schema position and skips transient fields") {
    val writer = SchemaBuilder.record("Annotated").namespace("com.sksamuel.avro4s.codecs.RecordDecodingTest")
      .fields().requiredInt("other").requiredInt("wire").endRecord()
    val decode = Decoder[Annotated].decode(writer)
    decode(recordOf(writer, 2002, 1001)) shouldBe Annotated(1001, None, 2002, 42)
  }

  test("a record without a decoded field is rejected, naming the field") {
    val schema = SchemaBuilder.record("Three").fields().requiredInt("a").requiredInt("b").endRecord()
    val decode = Decoder[Three].decode(schema)
    val thrown = intercept[Avro4sDecodingException](decode(DirectDecodeSupport.recordOf(schema, "a" -> 1, "b" -> 2)))
    thrown.getMessage should startWith("""Field "c" is missing from record Three""")
  }

  test("preparation rejects a non-record schema") {
    intercept[IllegalArgumentException](Decoder[Three].decode(Schema.create(Schema.Type.INT)))
  }

  test("non-record inputs are still rejected") {
    val decode = Decoder[Three].decode(AvroSchema[Three])
    intercept[Avro4sDecodingException](decode("not a record"))
  }
}
