package com.sksamuel.avro4s.github

import com.sksamuel.avro4s.{AvroSchema, Decoder, Encoder, FromRecord, SchemaFor, ToRecord}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

class GithubIssue885 extends AnyFunSuite with Matchers {

  test("support Option of sealed trait with 1 subtype") {
    sealed trait Example
    case class A(v: String) extends Example

    val value = Some(A("a"))

    val schema = AvroSchema[Option[Example]]
    val record = ToRecord[Option[Example]](schema).to(value)
    FromRecord[Option[Example]](schema).from(record) shouldBe value
  }

  test("an absent and a present value of a sealed trait with 1 subtype, in an Option") {
    sealed trait Example
    case class A(v: String) extends Example

    val schema = AvroSchema[Option[Example]]
    val encode = Encoder[Option[Example]].encode(schema)
    val decode = Decoder[Option[Example]].decode(schema)
    encode(None) shouldBe null
    for (value <- List(None, Some(A("a")))) decode(encode(value)) shouldBe value
  }
}
