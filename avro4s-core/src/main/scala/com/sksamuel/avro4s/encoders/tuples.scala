package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.{DirectWriter, Encoder}
import com.sksamuel.avro4s.avroutils.SchemaCopy
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData

trait TupleEncoders:
  given[A, B](using a: Encoder[A], b: Encoder[B]): Encoder[Tuple2[A, B]] = Tuple2Encoder(a, b)
  given[A, B, C](using a: Encoder[A], b: Encoder[B], c: Encoder[C]): Encoder[Tuple3[A, B, C]] = Tuple3Encoder(a, b, c)
  given[A, B, C, D](using a: Encoder[A], b: Encoder[B], c: Encoder[C], d: Encoder[D]): Encoder[Tuple4[A, B, C, D]] =
    Tuple4Encoder(a, b, c, d)
  given[A, B, C, D, E](using a: Encoder[A], b: Encoder[B], c: Encoder[C], d: Encoder[D], e: Encoder[E]): Encoder[Tuple5[A, B, C, D, E]] =
    Tuple5Encoder(a, b, c, d, e)

class Tuple2Encoder[A, B](a: Encoder[A], b: Encoder[B]) extends Encoder[Tuple2[A, B]] {
  override def directWriter(schema: Schema): DirectWriter[(A, B)] =
    TupleDirectWriters.tuple(this, classOf[Tuple2Encoder[?, ?]], 2, schema) { s =>
      Array[DirectWriter[?]](a.directWriter(s(0)), b.directWriter(s(1))).asInstanceOf[Array[DirectWriter[Any]]]
    }

  override def encode(schema: Schema): ((A, B)) => AnyRef = {
    val (nameA, encodeA) = TupleFields.prepare(schema, "_1", 0, a)
    val (nameB, encodeB) = TupleFields.prepare(schema, "_2", 1, b)
    { tuple =>
      val record = GenericData.Record(schema)
      record.put(nameA, encodeA(tuple._1))
      record.put(nameB, encodeB(tuple._2))
      record
    }
  }
}

class Tuple3Encoder[A, B, C](a: Encoder[A], b: Encoder[B], c: Encoder[C]) extends Encoder[Tuple3[A, B, C]] {
  override def directWriter(schema: Schema): DirectWriter[(A, B, C)] =
    TupleDirectWriters.tuple(this, classOf[Tuple3Encoder[?, ?, ?]], 3, schema) { s =>
      Array[DirectWriter[?]](a.directWriter(s(0)), b.directWriter(s(1)), c.directWriter(s(2))).asInstanceOf[Array[DirectWriter[Any]]]
    }

  override def encode(schema: Schema): ((A, B, C)) => AnyRef = {
    val (nameA, encodeA) = TupleFields.prepare(schema, "_1", 0, a)
    val (nameB, encodeB) = TupleFields.prepare(schema, "_2", 1, b)
    val (nameC, encodeC) = TupleFields.prepare(schema, "_3", 2, c)
    { tuple =>
      val record = GenericData.Record(schema)
      record.put(nameA, encodeA(tuple._1))
      record.put(nameB, encodeB(tuple._2))
      record.put(nameC, encodeC(tuple._3))
      record
    }
  }
}

class Tuple4Encoder[A, B, C, D](a: Encoder[A], b: Encoder[B], c: Encoder[C], d: Encoder[D]) extends Encoder[Tuple4[A, B, C, D]] {
  override def directWriter(schema: Schema): DirectWriter[(A, B, C, D)] =
    TupleDirectWriters.tuple(this, classOf[Tuple4Encoder[?, ?, ?, ?]], 4, schema) { s =>
      Array[DirectWriter[?]](a.directWriter(s(0)), b.directWriter(s(1)), c.directWriter(s(2)), d.directWriter(s(3))).asInstanceOf[Array[DirectWriter[Any]]]
    }

  override def encode(schema: Schema): ((A, B, C, D)) => AnyRef = {
    val (nameA, encodeA) = TupleFields.prepare(schema, "_1", 0, a)
    val (nameB, encodeB) = TupleFields.prepare(schema, "_2", 1, b)
    val (nameC, encodeC) = TupleFields.prepare(schema, "_3", 2, c)
    val (nameD, encodeD) = TupleFields.prepare(schema, "_4", 3, d)
    { tuple =>
      val record = GenericData.Record(schema)
      record.put(nameA, encodeA(tuple._1))
      record.put(nameB, encodeB(tuple._2))
      record.put(nameC, encodeC(tuple._3))
      record.put(nameD, encodeD(tuple._4))
      record
    }
  }
}

class Tuple5Encoder[A, B, C, D, E](a: Encoder[A], b: Encoder[B], c: Encoder[C], d: Encoder[D], e: Encoder[E]) extends Encoder[Tuple5[A, B, C, D, E]] {
  override def directWriter(schema: Schema): DirectWriter[(A, B, C, D, E)] =
    TupleDirectWriters.tuple(this, classOf[Tuple5Encoder[?, ?, ?, ?, ?]], 5, schema) { s =>
      Array[DirectWriter[?]](a.directWriter(s(0)), b.directWriter(s(1)), c.directWriter(s(2)), d.directWriter(s(3)), e.directWriter(s(4))).asInstanceOf[Array[DirectWriter[Any]]]
    }

  override def encode(schema: Schema): ((A, B, C, D, E)) => AnyRef = {
    val (nameA, encodeA) = TupleFields.prepare(schema, "_1", 0, a)
    val (nameB, encodeB) = TupleFields.prepare(schema, "_2", 1, b)
    val (nameC, encodeC) = TupleFields.prepare(schema, "_3", 2, c)
    val (nameD, encodeD) = TupleFields.prepare(schema, "_4", 3, d)
    val (nameE, encodeE) = TupleFields.prepare(schema, "_5", 4, e)
    { tuple =>
      val record = GenericData.Record(schema)
      record.put(nameA, encodeA(tuple._1))
      record.put(nameB, encodeB(tuple._2))
      record.put(nameC, encodeC(tuple._3))
      record.put(nameD, encodeD(tuple._4))
      record.put(nameE, encodeE(tuple._5))
      record
    }
  }
}

private[encoders] object TupleFields {
  def prepare[A](schema: Schema, name: String, index: Int, encoder: Encoder[A]): (String, A => AnyRef) = {
    val field = SchemaCopy.fieldFor(schema, name)
    // Preserve preparation of an unused optional tuple whose field is absent.
    // Such a tuple still fails at record.put when a value is actually encoded.
    if (field == null) (name, encoder.encode(schema.getFields.get(index).schema()))
    else (field.name(), encoder.encode(field.schema()))
  }
}
