package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{Schema, SchemaBuilder}
import org.apache.avro.io.{Encoder as AvroEncoder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

import java.io.ByteArrayOutputStream

object CustomDirectCodecTest {
  case class Code(text: String)
  given SchemaFor[Code] = SchemaFor[String].forType[Code]
  // An Option finds its value by this.
  given TypeGuardedDecoding[Code] = new TypeGuardedDecoding[Code] {
    override def guard(schema: Schema): PartialFunction[Any, Boolean] = { case _: CharSequence => true }
  }

  // The example in the documentation of DirectWriter.
  given Encoder[Code] = new Encoder[Code] {
    override def encode(schema: Schema): Code => AnyRef = code => code.text

    override def directWriter(schema: Schema): DirectWriter[Code] =
      if (schema.getType != Schema.Type.STRING) super.directWriter(schema)
      else new DirectWriter[Code] {
        override def write(code: Code, out: AvroEncoder): Unit = out.writeString(code.text)

        override def writeInUnion(code: Code, union: Schema, out: AvroEncoder): Boolean =
          val index = union.getIndexNamed("string")
          if (index != null) { out.writeIndex(index); write(code, out) }
          index != null
      }
  }

  // The example in the documentation of DirectReader.
  given Decoder[Code] = new Decoder[Code] {
    override def decode(schema: Schema): Any => Code = value => Code(value.toString)

    override def directReader(schema: Schema): DirectReader[Code] =
      if (schema.getType != Schema.Type.STRING) super.directReader(schema)
      else in => Code(in.readString())
  }

  case class Book(id: Int, code: Code, other: Option[Code], all: List[Code], name: String)
}

/** The examples in the documentation of DirectWriter and DirectReader, with the schemas that they do not expect. */
class CustomDirectCodecTest extends AnyFunSuite with Matchers {
  import CustomDirectCodecTest.{*, given}
  import DirectDecodeSupport.*

  private val string = Schema.create(Schema.Type.STRING)
  private val nullable = Schema.createUnion(Schema.create(Schema.Type.NULL), string)
  private val books = List(
    Book(1, Code("a"), Some(Code("b")), List(Code("c"), Code("é")), "one"),
    Book(2, Code(""), None, Nil, "two"))

  // The class needs a code and codes in its list. The second schema says that they can be null.
  for ((name, code) <- Seq("the schema of the class" -> string, "a schema with nulls" -> nullable))
    test(s"a custom codec with $name") {
      val schema = SchemaBuilder.record("Book").fields()
        .requiredInt("id")
        .name("code").`type`(code).noDefault()
        .name("other").`type`(nullable).noDefault()
        .name("all").`type`(Schema.createArray(code)).noDefault()
        .requiredString("name").endRecord()
      val out = new ByteArrayOutputStream()
      val stream = AvroOutputStream.binary[Book](schema, Encoder[Book]).to(out).build()
      books.foreach(stream.write)
      stream.close()
      out.toByteArray.toList shouldBe books.flatMap(write(Encoder[Book], schema, _))
      val (generic, direct) = bothStreams(Decoder[Book], schema, out.toByteArray)
      direct shouldBe generic
      generic shouldBe books.map(book => Right(normalize(book)))
    }
}
