package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.apache.avro.file.{DataFileReader, DataFileWriter, SeekableByteArrayInput}
import org.apache.avro.generic.GenericDatumReader
import org.scalacheck.Properties
import org.scalacheck.Prop.forAll

import java.io.ByteArrayOutputStream
import java.time.{Instant, LocalDate, LocalDateTime, LocalTime, ZoneOffset}
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Try

object DataFileScalarProperties extends Properties("Scalar data files") {
  private def read(bytes: Array[Byte]): List[Any] = {
    val reader = new DataFileReader[Any](new SeekableByteArrayInput(bytes), new GenericDatumReader[Any]())
    try reader.iterator().asScala.map {
      case text: CharSequence => text.toString
      case datum => datum
    }.toList finally reader.close()
  }

  private def compatible[T: SchemaFor: Encoder: Decoder](values: List[T], expected: List[Any]): Boolean = {
    val sink = new ByteArrayOutputStream()
    val out = AvroOutputStream.data[T].to(sink).build()
    try out.write(values) finally out.close()
    val bytes = sink.toByteArray
    val in = AvroInputStream.data[T].from(bytes).buildWithReaderSchema(AvroSchema[T])
    try read(bytes) == expected && in.iterator.toList == values finally in.close()
  }

  property("logical scalars expose the expected primitive data to Apache Avro") =
    forAll { (hi: Long, lo: Long, day: Int) =>
      val uuid = new UUID(hi, lo)
      val nanos = Math.floorMod(hi, 86400000000000L)
      // Stay within the common 64-bit nanosecond interval for both temporal encoders.
      val stamp = lo / 2
      val dateTime = LocalDateTime.ofEpochSecond(Math.floorDiv(stamp, 1000000000L),
        Math.floorMod(stamp, 1000000000), ZoneOffset.UTC)
      compatible(List(uuid), List(uuid.toString)) &&
        compatible(List(Instant.ofEpochMilli(hi)), List(hi)) &&
        compatible(List(LocalDate.ofEpochDay(day.toLong)), List(day)) &&
        compatible(List(LocalTime.ofNanoOfDay(nanos)), List(nanos)) &&
        compatible(List(dateTime), List(stamp))
    }

  property("unmodified primitive data remain readable with a generic reader") =
    forAll { (values: List[Int]) =>
      def unchanged[T: SchemaFor: Encoder: Decoder](convert: Int => T): Boolean = {
        val converted = values.map(convert)
        compatible(converted, converted)
      }
      unchanged(_ < 0) && unchanged(i => i) && unchanged(_.toLong * 123456789) &&
        unchanged(_.toFloat / 16) && unchanged(_.toDouble / 17) && unchanged(i => s"日$i")
    }

  property("a rejected value never appends a row or prevents later writes") =
    forAll { (before: List[Int], after: List[Int], mask: Int) =>
      val schema = AvroSchema[Int]
      val error = new IllegalArgumentException("rejected")
      var preparations = 0
      var calls = 0
      val encoder = new Encoder[String] {
        def encode(actual: Schema): String => AnyRef = {
          require(actual == schema)
          preparations += 1
          value => {
            calls += 1
            value match {
              case "invalid" => null
              case "reject" => throw error
              case number => Int.box(number.toInt ^ mask)
            }
          }
        }
      }
      val sink = new ByteArrayOutputStream()
      val out = AvroOutputStream.data(schema, encoder).to(sink).build()
      val errors = try {
        before.foreach(i => out.write(i.toString))
        val rejected = Try(out.write("reject")).failed.toOption
        val invalid = Try(out.write("invalid")).failed.toOption
        (mask :: after).foreach(i => out.write(i.toString))
        rejected.contains(error) && invalid.exists(_.isInstanceOf[DataFileWriter.AppendWriteException])
      } finally out.close()
      val expected = (before ++ (mask :: after)).map(_ ^ mask)
      errors && preparations == 1 && calls == expected.length + 2 && read(sink.toByteArray) == expected
    }
}
