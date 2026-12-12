package com.sksamuel.avro4s.streams.input

import com.sksamuel.avro4s.*
import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.file.{CodecFactory, DataFileWriter}
import org.apache.avro.generic.GenericDatumWriter
import org.scalacheck.Properties
import org.scalacheck.Prop.forAll

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, BufferedInputStream}
import java.nio.ByteBuffer
import scala.util.{Failure, Success, Try, Using}

object BlockRecoveryProperties extends Properties("Data file block recovery") {
  private val schema = AvroSchema[String]
  private val resolving = new Schema.Parser().parse(schema.toString)
  resolving.addProp("resolve", "true")

  // None represents a malformed string with a negative encoded length.
  private type Block = List[Option[String]]
  private def file(blocks: List[Block], compress: Boolean): (Array[Byte], List[Int]) = {
    val sink = new ByteArrayOutputStream()
    val writer = new DataFileWriter[String](new GenericDatumWriter[String](schema))
    if (compress) writer.setCodec(CodecFactory.deflateCodec(1))
    val ends = Using.resource(writer.create(schema, sink)) { out =>
      blocks.map { block =>
        block.foreach {
          case Some(value) => out.append(value)
          case None => out.appendEncoded(ByteBuffer.wrap(Array[Byte](1)))
        }
        out.sync().toInt
      }
    }
    (sink.toByteArray, ends)
  }

  private enum Event {
    case Value(text: String)
    case Damaged
    case Skipped(count: Long)
  }
  import Event.*

  private def expected(block: Block): List[Event] = {
    val (valid, damaged) = block.span(_.isDefined)
    val prefix = valid.flatten.map(Value(_))
    damaged match {
      case Nil => prefix
      case _ :: Nil => prefix :+ Damaged
      case _ :: tail => prefix ++ List(Damaged, Skipped(tail.size.toLong))
    }
  }

  property("mixed iterator views report one error per bad block and the exact unread suffix") =
    forAll { (raw: List[List[Byte]], compress: Boolean, resolve: Boolean, choices: List[Boolean]) =>
      val blocks = raw.take(8).map { block =>
        block.take(20).map(n => if (n % 5 == 0) None else Some(n.toString))
      } :+ List(Some("last"))
      val events = blocks.flatMap(expected)
      val source = AvroInputStream.data[String].from(file(blocks, compress)._1)
      Using.resource(if (resolve) source.buildWithReaderSchema(resolving) else source.build) { in =>
        events.zipWithIndex.forall { (event, i) =>
          val ready = in.tryIterator.hasNext && in.iterator.hasNext && in.tryIterator.hasNext
          val result = if (choices.lift(i).getOrElse(i % 2 == 0)) Try(in.iterator.next()) else in.tryIterator.next()
          val actual = result match {
            case Success(value) => Value(value)
            case Failure(e: SkippedDataFileRecordsException) => Skipped(e.skippedRecords)
            case Failure(_) => Damaged
          }
          ready && actual == event
        } && !in.tryIterator.hasNext && !in.iterator.hasNext
      }
    }

  property("a conversion failure consumes precisely one datum even with consecutive rejected values") =
    forAll { (values: List[Int], reject: Int, compress: Boolean) =>
      val rows = (reject :: reject :: values) :+ ~reject
      val error = new IllegalArgumentException("rejected")
      val decoder = Decoder[String].map(s => if (s == reject.toString) throw error else s.toInt)
      val bytes = file(List(rows.map(n => Some(n.toString))), compress)._1
      Using.resource(AvroInputStream.data[Int](using decoder).from(bytes).build) { in =>
        val results = in.tryIterator.take(rows.length + 1).toList
        results == rows.map(n => if (n == reject) Failure(error) else Success(n))
      }
    }

  property("cuts in block framing never duplicate data and detectable truncation reports one terminal error") =
    forAll { (seed: Int, equalCounts: Boolean, compress: Boolean, buffered: Boolean) =>
      // Counts at least 64 need two bytes in Avro's zig-zag encoding.
      val second = List.tabulate(64 + Math.floorMod(seed, 100))(i => s"$seed-$i")
      // Exercise stale-buffer replay deliberately, including multi-byte counts.
      val first = List.tabulate(if (equalCounts) second.size else 1 + Math.floorMod(seed, 63))(_.toString)
      val (bytes, ends) = file(List(first, second).map(_.map(s => Some(s))), compress)
      val boundary = ends.head
      val cut = boundary + 1 + Math.floorMod(seed, bytes.length - boundary - 1)
      val cuts = List(boundary, boundary + 1, boundary + 2, boundary + 3, cut, bytes.length - 1, bytes.length).distinct
      List(true, false).forall { inspect =>
        cuts.forall { end =>
          val raw = new ByteArrayInputStream(bytes.take(end))
          val source = if (buffered) new BufferedInputStream(raw, 17) else raw
          Using.resource(new AvroDataInputStream[String](source, None, None, inspect)) { in =>
            val remaining = in.tryIterator
            val rows = remaining.take(first.length).toList
            val tail = remaining.take(second.length + 1).toList
            // Only a count that never terminates is indistinguishable from EOF in the fallback.
            val partialCount = end == boundary + 1
            rows == first.map(Success(_)) && !in.iterator.hasNext &&
              (if (end == boundary || (partialCount && !inspect)) tail.isEmpty
               else if (end == bytes.length) tail == second.map(Success(_))
               else tail.size == 1 && tail.head.failed.toOption.exists(_.isInstanceOf[AvroRuntimeException]))
          }
        }
      }
    }

  property("ordinary files give identical rows with and without reflective framing access") =
    forAll { (values: List[Int], size: Byte, compress: Boolean) =>
      val strings = values.map(_.toString)
      val blocks = strings.grouped(Math.floorMod(size.toInt, 19) + 1).map(_.map(Some(_))).toList
      val (bytes, _) = file(blocks, compress)
      List(false, true).forall { enabled =>
        val source = new ByteArrayInputStream(bytes)
        Using.resource(new AvroDataInputStream[String](source, None, None, enabled)) { in =>
          in.iterator.toList == strings
        }
      }
    }
}
