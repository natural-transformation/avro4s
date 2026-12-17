package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sConfigurationException, Avro4sDecodingException, ReleasingData, StrictDecoding}
import com.sksamuel.avro4s.avroutils.SchemaHelper.promotes
import com.sksamuel.avro4s.schemas.{NanosOfTheDayLogicalType, TemporalLogicalTypes, TimestampNanosLogicalType}
import org.apache.avro.{LogicalTypes, Resolver, Schema}
import org.apache.avro.Resolver.{Action, Container, ReaderUnion, RecordAdjust, WriterUnion}
import org.apache.avro.generic.{GenericContainer, GenericFixed}

import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** Compares the schemas of one value: the one a decoder was prepared with, and the one of the data. */
private[avro4s] object FieldSchemas {

  def isNullable(schema: Schema): Boolean = schema.getType match {
    case Schema.Type.NULL => true
    case Schema.Type.UNION => schema.getTypes.asScala.exists(_.getType == Schema.Type.NULL)
    case _ => false
  }

  /** True for a schema without a unit, and without other schemas in it, except for the fields of a record. */
  def isPlain(schema: Schema): Boolean = logicalTypeName(schema) == null && (schema.getType match {
    case Schema.Type.UNION | Schema.Type.ARRAY | Schema.Type.MAP => false
    case _ => true
  })

  /**
    * True when both schemas give the numbers in a value a meaning, and not the same one: timestamps
    * in milliseconds and in microseconds, or decimals with different scales.
    */
  private def unitsDiffer(x: Schema, y: Schema): Boolean =
    logicalTypeName(x) != null && logicalTypeName(y) != null &&
      (unit(x) != unit(y) || scale(x) != scale(y))

  /**
    * A raw datum still has the writer's scale, time unit or numeric type, but the prepared
    * schema determines the Scala side of an Either and the order of enum cases.
    * Keep that layout, replacing only the affected leaves. Nested records
    * carry their own schemas and apply this rule to their fields in turn.
    */
  final case class RawField private (written: Schema, prepared: Schema, schema: Schema,
                                     requiresWriterUnits: Boolean, matched: Boolean = true,
                                     branches: List[RawField] = Nil, private val element: Option[RawField] = None,
                                     private val alternatives: Option[List[Schema]] = None) {

    // A mixed writer union needs a per-value check even if no branch
    // supplies a recognized unit. Only the selected branch can supply one.
    def decodeAlternatives[T](prepare: Schema => Any => T): Any => T = alternatives match {
      case None => prepare(schema)
      case Some(choices) =>
        // A custom decoder can require its own schema to prepare even
        // when it accepts text. Keep this separate from the writer scale.
        val original = try prepare(prepared) catch { case NonFatal(e) => (_: Any) => throw e }
        val readers = choices.map { source =>
          // Use the same unit comparison as a standalone field. The reader
          // schema can supply the unit, but the writer still names the branch.
          val raw = RawField(source, prepared)
          val s = raw.schema
          val read = if (s eq prepared) original else try prepare(s) catch {
            case e: Avro4sConfigurationException if StrictDecoding.current.rejects(e) => (_: Any) => throw e
            case NonFatal(_) if !raw.requiresWriterUnits && source.getProp("logicalType") == null => original
            // Report unsupported units only when their branch is read.
            case e: Avro4sConfigurationException => (_: Any) => throw e
            case NonFatal(e) =>
              val error = new Avro4sConfigurationException(s"Cannot read $source as $prepared")
              error.initCause(e)
              (_: Any) => throw error
          }
          source.getFullName -> read
        }.toMap
        // Unannotated values, including custom representations, belong to
        // the reader. Never borrow units from a neighbouring writer branch.
        value => {
          val name = alternativeName(value)
          readers.get(name) match {
            case Some(read) => read(value)
            case None =>
              val source = writerBranch(name)
              if (source != null && logicalTypeName(source) != null)
                throw new Avro4sConfigurationException(s"Cannot read $source as $prepared")
              if (source == null && value.isInstanceOf[GenericFixed])
                throw new Avro4sDecodingException(s"Cannot read fixed $name as $prepared", value)
              original(value)
          }
        }
    }

    // Unknown or already converted values can lack an Avro branch name.
    private[decoders] def writerBranch(name: String): Schema = {
      val index = written.getIndexNamed(name)
      if (index == null) null else written.getTypes.get(index)
    }

    private[decoders] def alternativeName(value: Any): String = value match {
      case container: GenericContainer => container.getSchema.getFullName
      case _: java.nio.ByteBuffer | _: Array[Byte] => "bytes"
      case _: CharSequence => "string"
      case _: Int => "int"
      case _: Long => "long"
      case _: Float => "float"
      case _: Double => "double"
      case _: Boolean => "boolean"
      case null => "null"
      case _ => ""
    }

    private[decoders] def hasAlternatives: Boolean = alternatives.nonEmpty

    private[decoders] def acceptsAlternative(value: Any): Boolean = {
      val name = alternativeName(value)
      alternatives.exists(_.exists(_.getFullName == name))
    }

    /** Remove the enclosing Option only. Element nulls belong to the child decoder. */
    def withoutNulls: RawField = branches match {
      case List(single) => single
      case _ if prepared.isUnion && isNullable(prepared) =>
        copy(written = RawField.nonNull(written), prepared = RawField.nonNull(prepared), schema = RawField.nonNull(schema))
      case _ => this
    }

    def child: RawField = element.getOrElse {
      val item = if (schema.getType == Schema.Type.ARRAY) schema.getElementType else schema.getValueType
      RawField(item, item)
    }
  }

  object RawField {
    private def nonNull(s: Schema): Schema = if (!s.isUnion || !isNullable(s)) s
      else notNull(s) match {
        case List(single) => single
        case Nil => s
        case many => Schema.createUnion(many.asJava)
      }

    def apply(written: Schema, prepared: Schema): RawField = {
      def container(child: RawField, target: Schema, rebuild: Schema => Schema): RawField = {
        val result = if (child.schema eq target) prepared else {
          val copy = rebuild(child.schema)
          copy.addAllProps(prepared)
          copy
        }
        RawField(written, prepared, result, child.requiresWriterUnits, element = Some(child))
      }

      if (written.isUnion || prepared.isUnion) union(written, prepared, writing = false)
      else if (bothAre(Schema.Type.ARRAY, written, prepared))
        container(apply(written.getElementType, prepared.getElementType), prepared.getElementType, Schema.createArray)
      else if (bothAre(Schema.Type.MAP, written, prepared))
        container(apply(written.getValueType, prepared.getValueType), prepared.getValueType, Schema.createMap)
      else {
        val units = unitsDiffer(written, prepared)
        val useWriter = units || written.getType != prepared.getType ||
          (written.getFullName != prepared.getFullName && sameLogicalFamily(written, prepared))
        RawField(written, prepared, if (useWriter) written else prepared, units)
      }
    }

    // A writer must bind each Scala alternative to one wire branch before
    // it has a datum. Only a reader can dispatch on the stored value.
    def unionForWrite(wire: Schema, derived: Schema): Schema =
      union(wire, derived, writing = true).schema

    private def union(written: Schema, prepared: Schema, writing: Boolean): RawField = {
      val sources = notNull(written)
      val targets = notNull(prepared)

      // A time or decimal may have changed storage. Match its logical family
      // before allowing a plain branch to claim its physical name.
      def exact(s: Schema, t: Schema): Boolean =
        s.getFullName == t.getFullName && (sameLogicalFamily(s, t) ||
          (logicalTypeName(s) == null && logicalTypeName(t) == null))

      lazy val remaining = sources.filterNot(s => targets.exists(exact(s, _)))
      lazy val unmatched = targets.filterNot(t => sources.exists(exact(_, t)))

      // When one side lacks a unit, reserve its physical match before
      // widening. A stronger logical match can still move a time or
      // decimal to another storage type, freeing this branch for promotion.
      def physical(s: Schema, t: Schema): Boolean =
        s.getFullName == t.getFullName &&
          !unmatched.exists(sameLogicalFamily(s, _)) && !remaining.exists(sameLogicalFamily(_, t))

      def choose(target: Schema): Option[Schema] = {
        if (sources.size == 1 && targets.size == 1) sources.headOption
        else sources.find(exact(_, target)).orElse {
          val candidates = remaining.filter(compatibleAlternative(_, target))
          candidates match {
            case Nil =>
              // An unannotated writer may rely on the reader's unit. Keep
              // incompatible annotations visible to the selected decoder too.
              remaining.find(physical(_, target))
            case numbers if numbers.forall(isPlainNumber) =>
              // A single int could feed either Long or Double. Retain the
              // existing 5.x guard priority even when Long also has an exact match.
              numbers match {
                case List(s) if !unmatched.exists(physical(s, _)) &&
                    targets.count(compatibleAlternative(s, _)) == 1 => Some(s)
                case _ => None
              }
            case List(s) if unmatched.count(compatibleAlternative(s, _)) == 1 => Some(s)
            case _ => throw new Avro4sConfigurationException(s"Ambiguous union branches in $written for $prepared")
          }
        }
      }

      // Exact matches keep their side. Plain storage can inherit the reader
      // unit unless a side without an exact match needs it for widening.
      def belongsTo(source: Schema, target: Schema): Boolean = {
        if (exact(source, target)) true
        else if (logicalTypeName(source) == null && source.getFullName == target.getFullName)
          !unmatched.exists(compatibleAlternative(source, _))
        else compatibleAlternative(source, target) && !targets.exists { other =>
          (other ne target) && (source.getFullName == other.getFullName || compatibleAlternative(source, other))
        }
      }

      def adapt(target: Schema): RawField = {
        val decimal = target.getLogicalType.isInstanceOf[LogicalTypes.Decimal]
        if (!writing && sources.size > 1) {
          val scalar = targets.size == 1
          // BigDecimals.AsString can consume decimal branches with their
          // writer scale. A text decoder still rejects them in rawText.
          val textWithDecimal = scalar && target.getType == Schema.Type.STRING &&
            sources.exists(_.getLogicalType.isInstanceOf[LogicalTypes.Decimal])
          if (decimal || textWithDecimal || TemporalLogicalTypes.isTime(target) || TemporalLogicalTypes.isTimestamp(target)) {
            // A scalar decoder can support other logical types itself. For
            // Either, offering those branches to both sides would change ownership.
            val choices = sources.filter(s => (scalar && logicalTypeName(s) != null) || belongsTo(s, target))
            if (scalar || choices.size > 1) {
              val primary = choices.find(s => s.getFullName == target.getFullName && belongsTo(s, target))
                .fold(target)(s => apply(s, target).schema)
              return RawField(written, target, primary, requiresWriterUnits = true, alternatives = Some(choices))
            }
          }
        }
        // A text alternative does not displace an unannotated binary
        // representation that inherits the Scala decimal's scale.
        if (writing && targets.size == 1 && decimal && sources.exists(_.getType == Schema.Type.STRING) &&
            !sources.exists(sameLogicalFamily(_, target))) {
          sources.find(s => logicalTypeName(s) == null && s.getFullName == target.getFullName) match {
            case Some(binary) => return apply(binary, target)
            case None =>
          }
        }
        choose(target) match {
          case Some(source) => apply(source, target)
          case None => RawField(target, target, target, requiresWriterUnits = false, matched = false)
        }
      }

      if (!prepared.isUnion) adapt(prepared).copy(written = written)
      else {
        val branches = targets.map(adapt)
        val updated = branches.map(_.schema)
        // If a decimal replaces a fixed branch with bytes and the other
        // alternative is plain bytes, an Avro union cannot represent both.
        // Keep the explicit branch bindings for raw Either decoding.
        val collision = updated.map(_.getFullName).distinct.size != updated.size
        val effective = if (collision || targets.lazyZip(updated).forall(_ eq _)) prepared else {
          val it = updated.iterator
          Schema.createUnion(prepared.getTypes.asScala.map(s => if (s.getType == Schema.Type.NULL) s else it.next()).asJava)
        }
        // A custom nullable decoder or decorator prepares the whole union.
        // It still needs to choose the unit of its one non-null side per datum.
        val alternatives = branches match {
          case List(single) => single.alternatives
          case _ => None
        }
        RawField(written, prepared, effective, collision || branches.exists(_.requiresWriterUnits),
          branches = branches, alternatives = alternatives)
      }
    }
  }

  private def isPlainNumber(s: Schema): Boolean = logicalTypeName(s) == null && (s.getType match {
    case Schema.Type.INT | Schema.Type.LONG | Schema.Type.FLOAT | Schema.Type.DOUBLE => true
    case _ => false
  })

  private def sameLogicalFamily(a: Schema, b: Schema): Boolean =
    logicalTypeName(a) != null && logicalTypeName(b) != null &&
      (logicalTypeName(a) == logicalTypeName(b) ||
        TemporalLogicalTypes.isTime(a) && TemporalLogicalTypes.isTime(b) ||
        TemporalLogicalTypes.isTimestamp(a) && TemporalLogicalTypes.isTimestamp(b))

  private def compatibleAlternative(a: Schema, b: Schema): Boolean =
    if (a.getType == Schema.Type.STRING && b.getLogicalType.isInstanceOf[LogicalTypes.Decimal]) true
    else if (logicalTypeName(a) != null || logicalTypeName(b) != null) sameLogicalFamily(a, b)
    else promotes(a.getType, b.getType)

  // Consult only after a conversion fails. A user decoder can legitimately
  // accept other representations. A union can have an unreadable alternative.
  def mayRead(written: Schema, prepared: Schema): Boolean = {
    import Schema.Type.*
    (written.getType, prepared.getType) match {
      case (UNION, _) => written.getTypes.asScala.exists(mayRead(_, prepared))
      case (_, UNION) => prepared.getTypes.asScala.exists(mayRead(written, _))
      case (ARRAY, ARRAY) => mayRead(written.getElementType, prepared.getElementType)
      case (MAP, MAP) => mayRead(written.getValueType, prepared.getValueType)
      case (STRING | BYTES | FIXED, STRING | BYTES | FIXED) => true
      case (from, to) => from == to || promotes(from, to)
    }
  }

  /** `schema` without its null branch, also in the elements of arrays and the values of maps. */
  def withoutNulls(schema: Schema): Schema = schema.getType match {
    case Schema.Type.UNION =>
      notNull(schema) match {
        case Nil => schema
        case List(single) => withoutNulls(single)
        case several => Schema.createUnion(several.asJava)
      }
    case Schema.Type.ARRAY => Schema.createArray(withoutNulls(schema.getElementType))
    case Schema.Type.MAP => Schema.createMap(withoutNulls(schema.getValueType))
    case _ => schema
  }

  /** Rejects a resolved schema pair that would silently change the meaning of its values. */
  def requireCompatibleUnits(writer: Schema, reader: Schema): Unit =
    mismatch(writer, reader).foreach { problem =>
      val location = if (problem.fields.isEmpty) "" else s" in writer field '${problem.fields.mkString(".")}'"
      throw new Avro4sConfigurationException(
        s"Values$location written as ${problem.written} would be read wrong as ${problem.read}. " +
          "Use the same logical type in the reader schema, or pass the writer schema as the reader schema too")
    }

  /**
    * Finds a value that Avro's resolver would read wrong, and gives its writer and its reader
    * schema. The resolver ignores units, and it takes the text of a decimal for its bytes.
    */
  def misread(writer: Schema, reader: Schema): Option[(Schema, Schema)] =
    mismatch(writer, reader).map(m => (m.written, m.read))

  private final case class Mismatch(written: Schema, read: Schema, fields: List[String])

  // Avoid resolving reader defaults twice when neither schema has a logical type.
  // Stop at nested records, which may be recursive, and let Avro resolve those.
  private def unannotated(schema: Schema, root: Boolean): Boolean = schema.getType match {
    case _ if schema.getLogicalType != null || schema.getProp("logicalType") != null => false
    case Schema.Type.RECORD if !root => false
    case Schema.Type.RECORD =>
      val fields = schema.getFields
      var i = 0
      while (i < fields.size && unannotated(fields.get(i).schema(), false)) i += 1
      i == fields.size
    case Schema.Type.UNION =>
      val types = schema.getTypes
      var i = 0
      while (i < types.size && unannotated(types.get(i), false)) i += 1
      i == types.size
    case Schema.Type.ARRAY => unannotated(schema.getElementType, false)
    case Schema.Type.MAP => unannotated(schema.getValueType, false)
    case _ => true
  }

  private def mismatch(writer: Schema, reader: Schema): Option[Mismatch] = {
    if (writer == reader || (unannotated(writer, root = true) && unannotated(reader, root = true))) return None

    // Records can hold themselves, and the resolver has one action for all uses of a record.
    val seen = mutable.Set.empty[Action]

    def find(action: Action, original: Schema): Option[Mismatch] =
      if (!seen.add(action)) None
      else action match {
        case record: RecordAdjust => findFirst(record.fieldActions, original)
        case union: WriterUnion => findFirst(union.actions, original)
        case union: ReaderUnion => find(union.actualAction, original)
        case container: Container =>
          val element = if (original.getType == Schema.Type.ARRAY) original.getElementType else original.getValueType
          find(container.elementAction, element)
        // A field that is skipped, or a value that is not read at all.
        case _ if action.`type` == Action.Type.SKIP || action.`type` == Action.Type.ERROR => None
        case _ => Option.when(isMisread(action.writer, action.reader))(Mismatch(action.writer, action.reader, Nil))
      }

    // Applying aliases can rename fields. The actions still follow the original writer
    // order, including skipped fields. Build the path only on the way out of a mismatch.
    def findFirst(actions: Array[Action], original: Schema): Option[Mismatch] = {
      var i = 0
      while (i < actions.length) {
        if (original.isUnion) {
          val problem = find(actions(i), original.getTypes.get(i))
          if (problem.isDefined) return problem
        } else {
          val field = original.getFields.get(i)
          val problem = find(actions(i), field.schema())
          if (problem.isDefined) return problem.map(m => m.copy(fields = field.name() :: m.fields))
        }
        i += 1
      }
      None
    }

    // Resolving defaults can decode values too; keep them out of Avro's singleton reader cache.
    find(Resolver.resolve(Schema.applyAliases(writer, reader), reader, ReleasingData), writer)
  }

  private def isMisread(written: Schema, read: Schema): Boolean = {
    def isDecimal(schema: Schema) = schema.getLogicalType.isInstanceOf[LogicalTypes.Decimal]
    def isText(schema: Schema) = schema.getType == Schema.Type.STRING
    unitsDiffer(written, read) || isText(written) && isDecimal(read) || isDecimal(written) && isText(read)
  }

  private def bothAre(expected: Schema.Type, a: Schema, b: Schema): Boolean = a.getType == expected && b.getType == expected

  // The branches of a schema without null: several for a union, otherwise one.
  private def notNull(schema: Schema): List[Schema] = schema.getType match {
    case Schema.Type.NULL => Nil
    case Schema.Type.UNION => schema.getTypes.asScala.toList.filterNot(_.getType == Schema.Type.NULL)
    case _ => List(schema)
  }

  // A local timestamp has the unit of the other timestamp of its name.
  private def unit(schema: Schema): String = logicalTypeName(schema).stripPrefix("local-")

  // Avro preserves the property of our legacy time type, but does not register a LogicalType for it.
  private def logicalTypeName(schema: Schema): String =
    if (schema.getLogicalType != null) schema.getLogicalType.getName
    else if (NanosOfTheDayLogicalType.matches(schema)) NanosOfTheDayLogicalType.getName
    else if (TimestampNanosLogicalType.matches(schema)) TimestampNanosLogicalType.getName
    else null

  // The scale of a decimal, which is 0 when its schema does not say. Other types have none.
  private def scale(schema: Schema): Option[Int] = schema.getLogicalType match {
    case decimal: LogicalTypes.Decimal => Some(decimal.getScale)
    case _ => None
  }
}
