package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.*
import org.apache.avro.{LogicalTypes, Schema}
import org.scalacheck.{Gen, Properties}
import org.scalacheck.Arbitrary.arbitrary
import org.scalacheck.Prop.forAll

import java.time.{Instant, LocalDate, LocalTime}
import scala.util.Try

object TemporalValueProperties extends Properties("Temporal values") {
  import DirectDecodeSupport.*
  import TemporalValueTest.*

  property("instant defaults and both encoders agree with the signed timestamp count") =
    forAll(arbitrary[Long], Gen.choose(0L, 999999L)) { (count, fraction) =>
      List(millis -> 1000000L, micros -> 1000L, nanos -> 1L).forall { (schema, unit) =>
        val perSecond = 1000000000L / unit
        val rounded = Instant.ofEpochSecond(Math.floorDiv(count, perSecond), Math.floorMod(count, perSecond) * unit)
        val value = rounded.plusNanos(fraction % unit)
        val optional = Schema.createUnion(Schema.create(Schema.Type.NULL), schema)
        val bytes = rawBytes(_.writeLong(count))
        DefaultResolver(value, schema) == Long.box(count) &&
          DefaultResolver(Some(value), optional) == Long.box(count) &&
          write(Encoder[Instant], schema, value).sameElements(bytes) &&
          rawBytes(Encoder[Instant].directWriter(schema).write(value, _)).sameElements(bytes) &&
          direct(Decoder[Instant], schema, bytes) == rounded && generic(Decoder[Instant], schema, bytes) == rounded
      }
    }

  property("sub-millisecond timestamp defaults reject out-of-range counts") =
    forAll(Gen.choose(1L, 1000000L)) { distance =>
      List(micros -> 1000000L, nanos -> 1000000000L).forall { (schema, perSecond) =>
        val unit = 1000000000L / perSecond
        List(BigInt(Long.MinValue) - distance, BigInt(Long.MaxValue) + distance).forall { count =>
          val value = Instant.ofEpochSecond((count / perSecond).toLong, (count % perSecond).toLong * unit)
          Try(DefaultResolver(value, schema)).failed.toOption.exists(_.isInstanceOf[ArithmeticException])
        }
      }
    }

  private def checkDate[T: SchemaFor: Encoder](value: T, day: Long): Boolean = {
    val schema = AvroSchema[T]
    val encoder = Encoder[T]
    def bytes = rawBytes(encoder.directWriter(schema).write(value, _))
    if (day.isValidInt) {
      val expected = rawBytes(_.writeInt(day.toInt))
      write(encoder, schema, value).sameElements(expected) && bytes.sameElements(expected)
    } else {
      Try(encoder.encode(schema)(value)).failed.toOption.exists(_.isInstanceOf[ArithmeticException]) &&
        Try(bytes).failed.toOption.exists(_.isInstanceOf[ArithmeticException])
    }
  }

  property("dates fit signed Avro days or fail on generic and direct paths") =
    forAll(arbitrary[Int], Gen.choose(1L, 1000000L)) { (n, distance) =>
      val last = Int.MaxValue.toLong + distance
      List(n.toLong, Int.MinValue.toLong - distance, last).forall(day => checkDate(LocalDate.ofEpochDay(day), day)) &&
        List(math.abs(n.toLong), last).forall { day =>
          val sqlDate = java.sql.Date.valueOf(LocalDate.ofEpochDay(day))
          checkDate(sqlDate, sqlDate.toLocalDate.toEpochDay)
        }
    }

  private val timeMicros = LogicalTypes.timeMicros().addToSchema(Schema.create(Schema.Type.LONG))
  private val timeNanos = AvroSchema[LocalTime]
  private val nul = Schema.create(Schema.Type.NULL)

  property("optional times use the physical int or long branch in either order") =
    forAll(Gen.choose(0L, 86399999999999L), arbitrary[Boolean]) { (n, nullFirst) =>
      List(timeMillis -> 1000000L, timeMicros -> 1000L, timeNanos -> 1L).forall { (field, unit) =>
        val schema = if (nullFirst) Schema.createUnion(nul, field) else Schema.createUnion(field, nul)
        val encoder = Encoder[Option[LocalTime]]
        val reader = Decoder[Option[LocalTime]].strict
        val index = if (nullFirst) 1 else 0
        List(Some(LocalTime.ofNanoOfDay(n)), None).forall { value =>
          val expected = rawBytes { out =>
            out.writeIndex(if (value.isDefined) index else 1 - index)
            value.foreach { _ =>
              if (field.getType == Schema.Type.INT) out.writeInt((n / unit).toInt)
              else out.writeLong(n / unit)
            }
          }
          val rounded = value.map(_ => LocalTime.ofNanoOfDay((n / unit) * unit))
          write(encoder, schema, value).sameElements(expected) &&
            rawBytes(encoder.directWriter(schema).write(value, _)).sameElements(expected) &&
            direct(reader, schema, expected) == rounded && generic(reader, schema, expected) == rounded
        }
      }
    }
}
