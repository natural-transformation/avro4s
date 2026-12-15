package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sConfigurationException, ReleasingData}
import com.sksamuel.avro4s.schemas.{NanosOfTheDayLogicalType, TimestampNanosLogicalType}
import org.apache.avro.{LogicalTypes, Resolver, Schema}
import org.apache.avro.Resolver.{Action, Container, ReaderUnion, RecordAdjust, WriterUnion}

import scala.collection.mutable
import scala.jdk.CollectionConverters.*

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
  final class RawField(written: Schema, prepared: Schema) {
    private var changedUnits = false
    private val adjusted = adaptSchema(written, prepared)
    val schema: Schema = if ((adjusted eq prepared) && typesDiffer(written, prepared)) written else adjusted
    def requiresWriterUnits: Boolean = changedUnits

    private def adaptSchema(written: Schema, prepared: Schema): Schema = {
      def copyProps(result: Schema): Schema = {
        result.addAllProps(prepared)
        result
      }

      if (written eq prepared) prepared
      else if (written.isUnion || prepared.isUnion) {
        val sources = notNull(written)
        val targets = notNull(prepared)
        lazy val unmatchedSources = sources.filterNot(s => targets.exists(_.getFullName == s.getFullName))
        lazy val unmatchedTargets = targets.filterNot(t => sources.exists(_.getFullName == t.getFullName))

        def adapt(target: Schema): Schema = {
          if (target.getType == Schema.Type.NULL) return target
          val source = if (sources.size == 1 && targets.size == 1) sources.headOption
          else sources.find(_.getFullName == target.getFullName).orElse {
            // A decimal can change storage, or time-millis can become time-micros.
            // Never borrow a branch that already matches another alternative.
            unmatchedSources.filter(compatibleAlternative(_, target)) match {
              case Nil => None
              case List(s) if unmatchedTargets.count(compatibleAlternative(s, _)) == 1 => Some(s)
              case _ => throw new Avro4sConfigurationException(s"Ambiguous union branches in $written for $prepared")
            }
          }
          source.fold(target)(adaptSchema(_, target))
        }

        if (!prepared.isUnion) adapt(prepared)
        else {
          val branches = prepared.getTypes.asScala
          val updated = branches.map(adapt)
          if (branches.indices.forall(i => branches(i) eq updated(i))) prepared
          else copyProps(Schema.createUnion(updated.asJava))
        }
      } else if (bothAre(Schema.Type.ARRAY, written, prepared)) {
        val element = adaptSchema(written.getElementType, prepared.getElementType)
        if (element eq prepared.getElementType) prepared else copyProps(Schema.createArray(element))
      } else if (bothAre(Schema.Type.MAP, written, prepared)) {
        val value = adaptSchema(written.getValueType, prepared.getValueType)
        if (value eq prepared.getValueType) prepared else copyProps(Schema.createMap(value))
      } else if (unitsDiffer(written, prepared)) {
        changedUnits = true
        written
      } else if (written.getFullName != prepared.getFullName && compatibleAlternative(written, prepared)) written
      else prepared
    }
  }

  private def compatibleAlternative(a: Schema, b: Schema): Boolean = {
    def family(s: Schema): String = logicalTypeName(s) match {
      case "time-millis" | "time-micros" | "nanos-of-the-day" => "time"
      case name => name
    }
    // Decimal text is safe only when the target explicitly requests a decimal.
    // Binding arbitrary decimal bytes to a String could silently produce UTF-8.
    if (a.getType == Schema.Type.STRING && b.getLogicalType.isInstanceOf[LogicalTypes.Decimal]) true
    else if (logicalTypeName(a) != null || logicalTypeName(b) != null)
      family(a) == family(b)
    else {
      import Schema.Type.*
      (a.getType, b.getType) match {
        case (INT, LONG | FLOAT | DOUBLE) | (LONG, FLOAT | DOUBLE) | (FLOAT, DOUBLE) => true
        case _ => false
      }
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

  // Compares two schemas, or the elements of two arrays, or the values of two maps. Records are not
  // taken apart, because their fields are compared when they are decoded.
  private def typesDiffer(a: Schema, b: Schema): Boolean = (notNull(a), notNull(b)) match {
    case (List(x), List(y)) if bothAre(Schema.Type.ARRAY, x, y) => typesDiffer(x.getElementType, y.getElementType)
    case (List(x), List(y)) if bothAre(Schema.Type.MAP, x, y) => typesDiffer(x.getValueType, y.getValueType)
    case (List(x), List(y)) => x.getType != y.getType
    case _ => false
  }

  private def bothAre(expected: Schema.Type, a: Schema, b: Schema): Boolean = a.getType == expected && b.getType == expected

  // The branches of a schema without null: several for a union, otherwise one.
  private def notNull(schema: Schema): List[Schema] =
    if (schema.getType == Schema.Type.UNION) schema.getTypes.asScala.toList.filter(_.getType != Schema.Type.NULL)
    else List(schema)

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
