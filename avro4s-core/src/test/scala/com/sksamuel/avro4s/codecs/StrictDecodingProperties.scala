package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.generic.GenericData
import org.scalacheck.{Arbitrary, Gen, Properties}
import org.scalacheck.Prop.forAll

import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try, Using}

object StrictDecodingProperties extends Properties("Strict decoding") {
  import DirectDecodeSupport.*
  import StrictDecodingTest.{Deferred, Nested, NullableByte, NullableFlag, Only, Text, Value, defaultId}

  private val nested = AvroSchema[Nested]
  private val item = nested.getField("values").schema().getElementType
  private val compatible = Decoder[Nested]
  private val strict = compatible.strict
  private val ids = Gen.choose(0, 8).flatMap(n => Gen.listOfN(n, Gen.uuid))

  property("a bad element fails exactly its own record, and only in strict mode") =
    forAll(ids, ids, Gen.uuid) { (before, after, next) =>
      def row(strings: List[String]) =
        recordOf(nested, "values" -> strings.map(s => recordOf(item, "id" -> s)).asJava)
      val first = before.map(_.toString) ::: ("invalid-" + next) :: after.map(_.toString)
      val bytes = binaryOf(nested, row(first), row(List(next.toString)))
      val fallback = Nested((before ::: defaultId :: after).map(Value(_)))

      def check(writer: Schema, decoder: Decoder[Nested], reject: Boolean): Boolean =
        Using.resource(AvroInputStream.binary[Nested](using decoder).from(bytes).build(writer, nested)) { in =>
          val it = in.iterator
          val firstOk = Try(it.next()) match {
            case Failure(_: IllegalArgumentException) => reject
            case Success(value) => !reject && value == fallback
            case _ => false
          }
          firstOk && it.next() == Nested(List(Value(next))) && !it.hasNext
        }

      List(nested, genericOnly(nested)).forall { writer =>
        check(writer, strict, true) && check(writer, compatible, false)
      }
    }

  private val sequence = Decoder[Seq[Value]]
  private val array = Schema.createArray(item)

  private val deferred = Decoder[Deferred]

  property("shared record converters keep lazy results independent of call order") =
    forAll(ids, Arbitrary.arbitrary[Boolean]) { (prefix, strictFirst) =>
      val from = FromRecord[Deferred](nested)(using deferred)
      val checked = new Decoder[Deferred] {
        def decode(s: Schema): Any => Deferred = row => from.from(row.asInstanceOf[GenericData.Record])
      }.strict.decode(nested)
      val values = LazyList.from(prefix.map(id => recordOf(item, "id" -> id.toString))) :+
        recordOf(item, "id" -> "invalid")
      val record = recordOf(nested, "values" -> values)
      val modes = List(strictFirst, !strictFirst, strictFirst)
      val results = modes.map(mode => if (mode) checked(record) else from.from(record))
      // Force the values only after every call, including the first cache misses.
      results.zip(modes).forall { (result, mode) =>
        result.values.take(prefix.size).toList == prefix.map(Value(_)) &&
          (if (mode) Try(result.values.last).failed.toOption.exists(_.isInstanceOf[IllegalArgumentException])
           else result.values.last == Value(defaultId))
      }
    }

  property("lazy elements retain the policy after the decoder returns") = forAll(ids) { prefix =>
    val rows = LazyList.from(prefix.map(id => recordOf(item, "id" -> id.toString))) :+
      recordOf(item, "id" -> "bad")
    val checked = sequence.strict.decode(array)(rows)
    val tolerant = sequence.decode(array)(rows)
    checked.take(prefix.size).toList == prefix.map(Value(_)) &&
      Try(checked.last).failed.toOption.exists(_.isInstanceOf[IllegalArgumentException]) &&
      tolerant.toList == (prefix :+ defaultId).map(Value(_))
  }

  private def checkNulls[T](tpe: Schema.Type, decoder: Decoder[T], input: Option[Any], zero: T, expected: Option[T]): Boolean = {
    val schema = Schema.createUnion(Schema.create(Schema.Type.NULL), Schema.create(tpe))
    val bytes = binaryOf(schema, input.orNull)
    val optional = new com.sksamuel.avro4s.decoders.OptionDecoder[T](decoder).strict
    def accepts(result: Try[T]): Boolean = result match {
      case Success(value) => expected.contains(value)
      case Failure(_: Avro4sDecodingException) => expected.isEmpty
      case _ => false
    }
    accepts(Try(generic(decoder.strict, schema, bytes))) && accepts(Try(direct(decoder.strict, schema, bytes))) &&
      generic(decoder, schema, bytes) == expected.getOrElse(zero) &&
      direct(decoder, schema, bytes) == expected.getOrElse(zero) &&
      generic(optional, schema, bytes) == expected && direct(optional, schema, bytes) == expected
  }

  property("null, zero and nonzero are distinct for nullable byte and boolean readers") =
    forAll { (flag: Option[Boolean], number: Option[Byte]) =>
      checkNulls(Schema.Type.BOOLEAN, Decoder[Boolean].map(identity), flag, false, flag) &&
        checkNulls(Schema.Type.INT, Decoder[Byte], number.map(_.toInt), 0.toByte, number)
    }

  // The declared element lacks this field. Its decoder is prepared only when
  // a lazy record with a newer writer schema is forced outside the strict call.
  private val empty = SchemaBuilder.record("Earlier").fields().endRecord()
  private val flags = Decoder[Seq[NullableFlag]].strict.decode(Schema.createArray(empty))
  private val octets = Decoder[Seq[NullableByte]].strict.decode(Schema.createArray(empty))

  property("late writer schemas preserve strict null checks for Boolean and Byte") =
    forAll { (flag: Boolean, n: Byte) =>
      def rows(field: String, kind: Schema.Type, value: Any) = {
        val union = Schema.createUnion(Schema.create(Schema.Type.NULL), Schema.create(kind))
        val writer = SchemaBuilder.record("Later").fields().name(field).`type`(union).noDefault().endRecord()
        LazyList(recordOf(writer, field -> value), recordOf(writer, field -> null))
      }
      val bools = flags(rows("flag", Schema.Type.BOOLEAN, flag))
      val bytes = octets(rows("value", Schema.Type.INT, n.toInt))
      bools.head == NullableFlag(flag) && bytes.head == NullableByte(n) &&
        Try(bools.last).failed.toOption.exists(_.isInstanceOf[Avro4sDecodingException]) &&
        Try(bytes.last).failed.toOption.exists(_.isInstanceOf[Avro4sDecodingException])
    }

  case class Evolved(@AvroAlias("old") id: Int, note: Option[String], revision: Int = 1,
                     @AvroTransient(useDefault = true) cache: Array[Byte] = new Array[Byte](1))
  private val old = SchemaBuilder.record("Evolved").fields().requiredInt("old").endRecord()
  private val evolved = Decoder[Evolved]

  property("aliases and absent fields work in both modes and transient defaults are fresh per read") =
    forAll { (a: Int, b: Int) =>
      val records = List(a, b).map(id => recordOf(old, "old" -> id))
      val bytes = binaryOf(old, records*)
      def check(values: List[Evolved]): Boolean =
        values.map(_.id) == List(a, b) && values.forall(v => v.note.isEmpty && v.revision == 1) &&
          (values.head.cache ne values.last.cache)
      List(evolved, evolved.strict).forall { decoder =>
        check(records.map(decoder.decode(old))) &&
          Using.resource(AvroInputStream.binary[Evolved](using decoder).from(bytes).build(old, old)) { in =>
            check(in.iterator.toList)
          }
      }
    }

  private val text = Decoder[Text].decode(AvroSchema[Text])
  private val singleton = Decoder[Only.type]

  property("only parameterless records can be constructed from enum symbols") = forAll(Gen.alphaNumStr) { suffix =>
    val name = "Symbol_" + suffix
    val schema = SchemaBuilder.enumeration("Labels").symbols(name)
    val symbol = new GenericData.EnumSymbol(schema, name)
    Try(text(symbol)).failed.toOption.exists(_.isInstanceOf[Avro4sDecodingException]) &&
      singleton.decode(schema)(symbol) == Only
  }
}
