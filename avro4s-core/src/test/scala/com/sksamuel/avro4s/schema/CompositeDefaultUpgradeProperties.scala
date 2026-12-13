package com.sksamuel.avro4s.schema

import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.codecs.DirectDecodeSupport.{direct, generic, rawBytes}
import org.apache.avro.Schema
import org.apache.avro.generic.{GenericData, IndexedRecord}
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Prop.forAll

object CompositeDefaultUpgradeProperties extends Properties("Composite default upgrades") {
  import CompositeDefaultUpgradeTest.{given, *}

  private val pay = Gen.oneOf(arbitrary[Int].map(Card.apply), arbitrary[Int].map(Cash.apply))
  private val tone = Gen.oneOf(Tone.Low, Tone.High)
  private val rows = for {
    id <- arbitrary[Int]
    p <- pay
    opt <- Gen.option(pay)
    xs <- Gen.option(Gen.listOf(arbitrary[Int]))
    t <- Gen.option(tone)
    text <- Gen.oneOf(tone.map(Left(_)), Gen.alphaNumStr.map(Right(_)))
    record <- Gen.oneOf(Gen.alphaNumStr.map(s => Left(Inner(id, s))), Gen.alphaNumStr.map(s => Right(Named(s))))
  } yield Required(id, p, opt, WithList(xs), WithTone(t), text, record)

  property("omitting the six unsafe defaults keeps the 5.3.0 branch indices for present fields") = {
    val schema = new Schema.Parser().parse(AvroSchema[Required].toString)
    val writer = Encoder[Required].directWriter(schema)
    val reader = Decoder[Required].strict
    forAll(rows) { row =>
      val expected = rawBytes { out =>
        def payment(value: Pay, first: Int): Unit = value match {
          case Cash(n) => out.writeIndex(first); out.writeInt(n)
          case Card(n) => out.writeIndex(first + 1); out.writeInt(n)
        }
        out.writeInt(row.id)
        payment(row.pay, 0)
        row.optional.fold(out.writeIndex(0))(payment(_, 1))
        row.list.xs match {
          case None => out.writeIndex(1)
          case Some(xs) =>
            out.writeIndex(0)
            out.writeArrayStart()
            out.setItemCount(xs.size)
            xs.foreach { x => out.startItem(); out.writeInt(x) }
            out.writeArrayEnd()
        }
        row.tone.t match {
          case None => out.writeIndex(1)
          case Some(t) => out.writeIndex(0); out.writeEnum(t.ordinal)
        }
        row.text match {
          case Left(t) => out.writeIndex(0); out.writeEnum(t.ordinal)
          case Right(s) => out.writeIndex(1); out.writeString(s)
        }
        row.record match {
          case Left(inner) => out.writeIndex(0); out.writeInt(inner.a); out.writeString(inner.s)
          case Right(named) => out.writeIndex(1); out.writeString(named.s)
        }
      }
      rawBytes(writer.write(row, _)).sameElements(expected) &&
        direct(reader, schema, expected) == row && generic(reader, schema, expected) == row
    }
  }

  property("restored schemas can still supply ordinary record and union defaults") = {
    val record = restore[Inner](serialize(SchemaFor[Inner]))
    val union = restore[Pay](serialize(SchemaFor[Pay]))
    def materialize[T](sf: SchemaFor[T], value: T): IndexedRecord = {
      val field = new Schema.Field("added", sf.schema, null, sf.nestedDefault(value, sf.schema))
      GenericData.get().getDefaultValue(field).asInstanceOf[IndexedRecord]
    }
    forAll(arbitrary[Int], Gen.alphaNumStr) { (n, s) =>
      val inner = materialize(record, Inner(n, s))
      val cash = materialize(union, Cash(n))
      inner.get(0) == n && inner.get(1).toString == s && cash.getSchema.getName == "Cash" && cash.get(0) == n
    }
  }
}
