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
  def unitsDiffer(a: Schema, b: Schema): Boolean = differ(a, b) { (x, y) =>
    logicalTypeName(x) != null && logicalTypeName(y) != null &&
      (unit(x) != unit(y) || scale(x) != scale(y))
  }

  /** True when the values have different types: decimals as bytes and as fixed, for example. */
  def typesDiffer(a: Schema, b: Schema): Boolean = differ(a, b)(_.getType != _.getType)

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
    misread(writer, reader).foreach { (written, read) =>
      throw new Avro4sConfigurationException(
        s"Values written as $written would be read wrong as $read. Use the same logical type in the reader schema, " +
          "or pass the writer schema as the reader schema too")
    }

  /**
    * Finds a value that Avro's resolver would read wrong, and gives its writer and its reader
    * schema. The resolver ignores units, and it takes the text of a decimal for its bytes.
    */
  def misread(writer: Schema, reader: Schema): Option[(Schema, Schema)] = {
    // Records can hold themselves, and the resolver has one action for all uses of a record.
    val seen = mutable.Set.empty[Action]

    def find(action: Action): Option[(Schema, Schema)] =
      if (!seen.add(action)) None
      else action match {
        case record: RecordAdjust => findFirst(record.fieldActions)
        case union: WriterUnion => findFirst(union.actions)
        case union: ReaderUnion => find(union.actualAction)
        case container: Container => find(container.elementAction)
        // A field that is skipped, or a value that is not read at all.
        case _ if action.`type` == Action.Type.SKIP || action.`type` == Action.Type.ERROR => None
        case _ => Option.when(isMisread(action.writer, action.reader))((action.writer, action.reader))
      }

    def findFirst(actions: Array[Action]): Option[(Schema, Schema)] = actions.iterator.flatMap(find).nextOption()

    if (writer == reader) None
    // Resolving defaults can decode values too; keep them out of Avro's singleton reader cache.
    else find(Resolver.resolve(Schema.applyAliases(writer, reader), reader, ReleasingData))
  }

  private def isMisread(written: Schema, read: Schema): Boolean = {
    def isDecimal(schema: Schema) = schema.getLogicalType.isInstanceOf[LogicalTypes.Decimal]
    def isText(schema: Schema) = schema.getType == Schema.Type.STRING
    unitsDiffer(written, read) || isText(written) && isDecimal(read) || isDecimal(written) && isText(read)
  }

  // Compares two schemas, or the elements of two arrays, or the values of two maps. Records are not
  // taken apart, because their fields are compared when they are decoded.
  private def differ(a: Schema, b: Schema)(test: (Schema, Schema) => Boolean): Boolean = (notNull(a), notNull(b)) match {
    case (List(x), List(y)) if bothAre(Schema.Type.ARRAY, x, y) => differ(x.getElementType, y.getElementType)(test)
    case (List(x), List(y)) if bothAre(Schema.Type.MAP, x, y) => differ(x.getValueType, y.getValueType)(test)
    case (List(x), List(y)) => test(x, y)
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
