package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{StrictDecoding, UnfitEnumException}

import com.sksamuel.avro4s.{AvroTransient, Decoder, DirectDecodingFailure, DirectReader, GenericValueReader}
import magnolia1.CaseClass
import org.apache.avro.Schema
import org.apache.avro.generic.GenericDatumReader
import org.apache.avro.io.{Decoder => AvroDecoder}

import scala.deriving.Mirror
import scala.util.control.NonFatal

/**
  * Direct reading of case classes, the counterpart of [[RecordDecoder]].
  *
  * Failure rules, the same as [[RecordDecoder]] on a generic record:
  *  - a field whose conversion fails takes the parameter default when there is one, unless a
  *    record inside it lacks a required field (see [[MissingFieldException]]), an enum
  *    does not fit the data, or the selected policy rejects the failure;
  *  - a parameter without a field in the schema takes its default, or what its type has for an
  *    absent value. Without those, that is a failure;
  *  - otherwise the failure of the first failing parameter (in parameter order) is thrown,
  *    and nothing is constructed;
  *  - here, in addition, the failure is thrown only after the whole record is consumed,
  *    so the input stays at a record boundary. The fields that the failure makes useless are
  *    read as generic values and not converted, so no further user code runs for them.
  */
private[decoders] object DirectRecords {

  /**
    * A deliberately small projection path. Every retained field has exactly the same schema and
    * arrives in constructor order. Only known, non-converting leaf decoders are accepted: a custom
    * decoder must continue to see the resolved reader record, after Avro has read all its bytes.
    * Eligibility never prepares a decoder or evaluates a parameter default.
    */
  def projection[T](ctx: CaseClass[Decoder, T], mirror: Mirror.Product,
                    writer: Schema, reader: Schema): DirectReader[T] = {
    if (mirror == null || writer.getType != Schema.Type.RECORD || reader.getType != Schema.Type.RECORD ||
      writer.getFullName != reader.getFullName || !writer.getAliases.isEmpty || !reader.getAliases.isEmpty ||
      writer.getProp("logicalType") != null || reader.getProp("logicalType") != null) return null
    val written = writer.getFields
    val retained = reader.getFields
    val params = ctx.params
    if (written.size <= retained.size || params.length != retained.size) return null
    val positions = new Array[Int](params.length)
    var i = 0
    var previous = -1
    while (i < params.length) {
      val field = retained.get(i)
      val original = writer.getField(field.name)
      val param = params(i)
      if (original == null || original.pos <= previous || original.schema != field.schema ||
        field.hasDefaultValue || !field.aliases.isEmpty || !original.aliases.isEmpty ||
        param.label != field.name || param.annotations.nonEmpty || !plainLeaf(param.typeclass, field.schema)) return null
      positions(i) = original.pos
      previous = original.pos
      i += 1
    }
    // Use the reader's actual schema objects for all preparation, never the equal writer copies.
    val readers = Array.tabulate(params.length)(i =>
      params(i).typeclass.directReader(retained.get(i).schema).asInstanceOf[DirectReader[Any]])
    val fields = Array.tabulate(written.size)(i => written.get(i).schema)
    new ProjectedRecordReader[T](mirror, readers, positions, fields)
  }

  private def plainLeaf(decoder: Decoder[?], schema: Schema): Boolean =
    if (schema.getLogicalType != null || schema.getProp("logicalType") != null) false
    else schema.getType match {
      case Schema.Type.INT => (decoder eq Decoder[Int]) || (decoder eq Decoder[Byte]) || (decoder eq Decoder[Short])
      case Schema.Type.LONG => decoder eq Decoder[Long]
      case Schema.Type.FLOAT => decoder eq Decoder[Float]
      case Schema.Type.DOUBLE => decoder eq Decoder[Double]
      case Schema.Type.BOOLEAN => decoder eq Decoder[Boolean]
      case Schema.Type.STRING => decoder eq StringDecoder
      case Schema.Type.BYTES | Schema.Type.FIXED => (decoder eq ArrayByteDecoder) || (decoder eq ByteBufferDecoder)
      case _ => false
    }

  /**
    * Prepares a reader for a RECORD schema, or returns null when the record must use
    * the fallback reader. It falls back when the schema is not a RECORD, when Avro converts
    * the record's logical type, or when two parameters read the same schema field: a direct
    * reader consumes a field only once.
    *
    * It also falls back when the schema has the fields in another order than the parameters.
    * Decoders and defaults are code of the user. RecordDecoder runs them in parameter order, and
    * a direct reader can only run them as the fields arrive.
    *
    * The fallback is decided before anything is prepared, so every field decoder is
    * prepared exactly once either way. The preparation then follows [[RecordDecoder]]:
    * same parameter order, same checks, same exceptions.
    *
    * @param mirror the case class mirror, or null to construct through `ctx.rawConstruct`
    */
  def reader[T](ctx: CaseClass[Decoder, T], mirror: Mirror.Product, schema: Schema, noneFlags: String): DirectReader[T] =
    if (!DirectReader.isPlain(schema, Schema.Type.RECORD)) null
    else {
      val params = ctx.params
      val fields = schema.getFields
      // Pass 1: find the field of every parameter, without preparing anything.
      // The values of the parameters that read no field: transient, or not in the schema.
      val computed = new Array[() => Any](params.length)
      val positions = new Array[Int](params.length)
      java.util.Arrays.fill(positions, -1)
      val slotOfField = new Array[Int](fields.size)
      java.util.Arrays.fill(slotOfField, -1)
      var shared = false
      var i = 0
      while (i < params.length) {
        val param = params(i)
        // Same annotation lookups as RecordDecoder.fieldDecoder and SchemaFieldDecoder.
        param.annotations.find(_.isInstanceOf[AvroTransient]) match {
          case Some(transient: AvroTransient) =>
            val decoder = TransientFieldDecoder.prepare(param, transient.useDefault, noneFlags)
            // It ignores the record.
            computed(i) = () => decoder.decode(null)
          case _ =>
            val field = SchemaFieldDecoder.findField(schema, SchemaFieldDecoder.fieldName(param), param.annotations)
            if (field == null) {
              val decoder = new SchemaFieldDecoder(param, schema)
              computed(i) = () => decoder.missingValue(schema)
            } else {
              positions(i) = field.pos
              if (slotOfField(field.pos) != -1) shared = true else slotOfField(field.pos) = i
            }
        }
        i += 1
      }
      if (shared || !inSchemaOrder(positions)) null
      else {
        // Pass 2: prepare the field readers in parameter order, failing like SchemaFieldDecoder.
        val readers = new Array[DirectReader[Any]](params.length)
        i = 0
        while (i < params.length) {
          if (computed(i) == null) readers(i) = fieldReader(params(i).typeclass, fields.get(positions(i)).schema())
          i += 1
        }
        val failures = new RecordFailures[T](ctx, schema)
        val unused = unusedReaders(slotOfField, schema)
        // Measured on the Order record of the benchmarks: values array + rawConstruct 3,008 B, values
        // array + mirror 2,864 B, fields straight into the mirror 2,656 B per decoded Order.
        new InOrderRecordReader[T](ctx, mirror, readers, computed, positions, unused, failures)
      }
    }

  /**
    * The reader of one field. Like SchemaFieldDecoder.prepare: a value that is required here can have
    * been optional in the data. Most decoders reject the union with null that it then has, so they are
    * prepared for the values that are not null. Those values are read as generic ones.
    */
  private def fieldReader(decoder: Decoder[?], fieldSchema: Schema): DirectReader[Any] = {
    val reader =
      try decoder.directReader(fieldSchema)
      catch { case NonFatal(ex) =>
        val required = FieldSchemas.withoutNulls(fieldSchema)
        if (required == fieldSchema) throw ex
        val decode = try decoder.decode(required) catch { case NonFatal(_) => throw ex }
        DirectReader.generic(decode, fieldSchema)
      }
    reader.asInstanceOf[DirectReader[Any]]
  }

  private val noReaders = new Array[GenericValueReader](0)

  /**
    * The readers of the schema fields without a parameter, null for the others. Most schemas have no such
    * field, and then this is an empty array. It runs once per stream, so it is a plain loop.
    */
  private def unusedReaders(slotOfField: Array[Int], schema: Schema): Array[GenericValueReader] = {
    var readers = noReaders
    var f = 0
    while (f < slotOfField.length) {
      if (slotOfField(f) < 0) {
        if (readers.length == 0) readers = new Array[GenericValueReader](slotOfField.length)
        readers(f) = new GenericValueReader(schema.getFields.get(f).schema())
      }
      f += 1
    }
    readers
  }

  /**
    * True when the parameters that read fields read them in schema order. The schema can have other
    * fields too. The other parameters, with the position -1, read nothing, so they can sit anywhere.
    */
  private def inSchemaOrder(positions: Array[Int]): Boolean = {
    var last = -1
    var ordered = true
    var i = 0
    while (ordered && i < positions.length) {
      if (positions(i) >= 0) {
        ordered = positions(i) > last
        last = positions(i)
      }
      i += 1
    }
    ordered
  }
}

/** What the record reader does after the value of a field failed to convert. */
private[decoders] final class RecordFailures[T](ctx: CaseClass[Decoder, T], schema: Schema) extends Serializable {
  private val policy = StrictDecoding.current

  /**
    * The default that replaces the failed value of parameter `i`. Without a default, the
    * failure is thrown. A default that cannot be computed is a conversion failure of its own.
    *
    * A default runs for each record that needs it, and only then, as in SchemaFieldDecoder.
    */
  def insteadOf(failure: DirectDecodingFailure, i: Int): Any =
    failure.getCause match {
      // A default must not hide these, see SchemaFieldDecoder.tryDecode.
      case _: (MissingFieldException | UnfitEnumException) => throw failure
      case error if !NonFatal(error) => throw failure
      case error if policy.rejects(error) || StrictDecoding.current.rejects(error) => throw failure
      case _ => DirectReader.guard(defaults(i).evaluate()).getOrElse(throw failure)
    }

  @transient private lazy val defaults: Array[ParameterDefault] =
    Array.tabulate(ctx.params.length)(i => new ParameterDefault(ctx.params(i)))

  /** Reads field `f` of a record that has already failed, without converting it. */
  def skip(in: AvroDecoder, f: Int): Unit = unconverted(f).read(in)

  def fieldCount: Int = schema.getFields.size

  // One reader per schema field. Building one is expensive, because Avro resolves the whole
  // schema of the field. So they are built at the first failure only, and kept.
  @transient private lazy val unconverted: Array[GenericValueReader] =
    Array.tabulate(fieldCount)(f => new GenericValueReader(schema.getFields.get(f).schema()))
}

/** The Scala default of a parameter. To find it takes reflection, so that is done once, and only when it is needed. */
private final class ParameterDefault(param: CaseClass.Param[?, ?]) {
  lazy val evaluate: () => Option[Any] = ScalaDefault.evaluator(param)
}

/**
  * Reads a record whose fields arrive in constructor order, straight into the constructor.
  *
  * The mirror's `fromProduct` asks for element 0, 1, ... once each, in order, and then
  * calls the constructor (see [[RecordConstruction]]; a hand-written one gets an array of all
  * elements). Each element is read from the input when it is asked for. So there is no values array and
  * no tuple: the only extra object is the small [[FieldStream]] per record (24 bytes).
  * The generic path does the same with its [[RecordFieldsProduct]].
  *
  * The parameters that are not `computed` read fields of the record schema, in order. The value of a
  * schema field without a parameter is read and dropped, so Avro's checks still apply to it.
  *
  * @param positions the schema field that each parameter reads, or -1
  * @param unused    see [[DirectRecords.unusedReaders]]
  */
private final class InOrderRecordReader[T](ctx: CaseClass[Decoder, T],
                                           mirror: Mirror.Product,
                                           readers: Array[DirectReader[Any]],
                                           computed: Array[() => Any],
                                           positions: Array[Int],
                                           unused: Array[GenericValueReader],
                                           failures: RecordFailures[T]) extends DirectReader[T] {

  // The schema field that comes next when the first n parameters are done, for each n.
  // A plain loop, because this runs once per stream.
  private val nextField: Array[Int] = {
    val next = new Array[Int](positions.length + 1)
    var n = 0
    while (n < positions.length) {
      next(n + 1) = if (positions(n) < 0) next(n) else positions(n) + 1
      n += 1
    }
    next
  }

  override def read(in: AvroDecoder): T = {
    val value = construct(in)
    skipUnused(in, nextField(arity), unused.length)
    value
  }

  private def skipUnused(in: AvroDecoder, from: Int, until: Int): Unit = {
    var f = from
    while (f < until) {
      unused(f).read(in)
      f += 1
    }
  }

  private def construct(in: AvroDecoder): T = {
    val fields = new FieldStream(in, this)
    try
      if (mirror != null) mirror.fromProduct(fields).asInstanceOf[T]
      else ctx.rawConstruct(allOf(fields))
    catch {
      // The element that failed has already consumed the rest of the record.
      case e: DirectDecodingFailure => throw e
      // No element was being read, so the constructor failed, or the cast of an element to
      // its parameter type (for instance, a value from a custom decoder). That is a
      // conversion failure: consume the fields that are left, then throw it.
      // While an element is being read, an exception comes from the Avro decoder and passes
      // through unchanged.
      case e: Throwable if fields.elementsRead >= 0 =>
        skipFrom(in, fields.elementsRead)
        throw new DirectDecodingFailure(e)
    }
  }

  // For a hand-written mirror, which can ask for its elements in any order.
  private def allOf(fields: FieldStream[T]): Array[Any] = {
    val values = new Array[Any](arity)
    var i = 0
    while (i < arity) {
      values(i) = fields.productElement(i)
      i += 1
    }
    values
  }

  def arity: Int = readers.length

  /** Reads (or computes) the value of parameter `n`. See FieldStream. */
  def element(in: AvroDecoder, n: Int): Any =
    try {
      val compute = computed(n)
      // A transient parameter, and one without a field, need no input. Their failures are not
      // defaulted, as in RecordDecoder.
      if (compute != null) DirectReader.guard(compute())
      else {
        skipUnused(in, nextField(n), positions(n))
        try readers(n).read(in) catch { case e: DirectDecodingFailure => failures.insteadOf(e, n) }
      }
    } catch {
      case e: DirectDecodingFailure =>
        // The first failing parameter wins. Consume the rest of the record, then throw.
        skipFrom(in, n + 1)
        throw e
    }

  /** Reads all fields that are left when the parameters before `start` are done, without converting them. */
  private def skipFrom(in: AvroDecoder, start: Int): Unit =
    for (f <- nextField(start) until failures.fieldCount) failures.skip(in, f)
}

/**
  * The read-once [[Product]] that [[InOrderRecordReader]] hands to `fromProduct`.
  * It holds only the input, the reader and a counter. It lives for one record and is never
  * shared, so it is thread-safe.
  */
private final class FieldStream[T](in: AvroDecoder, reader: InOrderRecordReader[T]) extends Product {
  /** How many elements were read, or -1 while one is being read. One Int keeps this object at 24 bytes. */
  var elementsRead = 0

  override def productArity: Int = reader.arity

  override def productElement(n: Int): Any = {
    elementsRead = -1
    val value = reader.element(in, n)
    elementsRead = n + 1
    value
  }

  // This view is not a value: it is never compared with anything.
  override def canEqual(that: Any): Boolean = false
}

/**
  * Reads only a proven leaf projection. Omitted values use Avro's own skip operation, as its
  * resolving reader does. In particular, ignored enum indexes are not decoded or validated.
  * The last element consumes trailing omitted fields before returning to the mirror, so the
  * constructor runs only after the whole datum has been read, just like the generic path.
  */
private final class ProjectedRecordReader[T](mirror: Mirror.Product,
                                               readers: Array[DirectReader[Any]],
                                               positions: Array[Int],
                                               fields: Array[Schema]) extends DirectReader[T] {
  def arity: Int = readers.length

  override def read(in: AvroDecoder): T = {
    if (arity == 0) skip(in, 0, fields.length)
    val product = new ProjectedFields(in, this)
    try mirror.fromProduct(product).asInstanceOf[T]
    catch {
      // Leaf readers here have no Scala conversion failures. An exception while reading a
      // field belongs to Avro; after the last field it belongs to the constructor.
      case error: Throwable if product.elementsRead >= 0 => throw new DirectDecodingFailure(error)
    }
  }

  def element(in: AvroDecoder, n: Int): Any = {
    skip(in, if (n == 0) 0 else positions(n - 1) + 1, positions(n))
    val value = readers(n).read(in)
    if (n == arity - 1) skip(in, positions(n) + 1, fields.length)
    value
  }

  private def skip(in: AvroDecoder, from: Int, until: Int): Unit = {
    var i = from
    while (i < until) {
      GenericDatumReader.skip(fields(i), in)
      i += 1
    }
  }
}

private final class ProjectedFields[T](in: AvroDecoder, reader: ProjectedRecordReader[T]) extends Product {
  var elementsRead = 0
  override def productArity: Int = reader.arity
  override def productElement(n: Int): Any = {
    elementsRead = -1
    val value = reader.element(in, n)
    elementsRead = n + 1
    value
  }
  override def canEqual(that: Any): Boolean = false
}
