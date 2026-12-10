package com.sksamuel.avro4s.decoders

import org.apache.avro.{LogicalTypes, Schema}

import scala.jdk.CollectionConverters.*

/** Compares the schemas of one value: the one a decoder was prepared with, and the one of the data. */
private[avro4s] object FieldSchemas {

  def isNullable(schema: Schema): Boolean = schema.getType match {
    case Schema.Type.NULL => true
    case Schema.Type.UNION => schema.getTypes.asScala.exists(_.getType == Schema.Type.NULL)
    case _ => false
  }

  /** True for a schema without a unit, and without other schemas in it, except for the fields of a record. */
  def isPlain(schema: Schema): Boolean = schema.getLogicalType == null && (schema.getType match {
    case Schema.Type.UNION | Schema.Type.ARRAY | Schema.Type.MAP => false
    case _ => true
  })

  /**
    * True when both schemas give the numbers in a value a meaning, and not the same one: timestamps
    * in milliseconds and in microseconds, or decimals with different scales.
    */
  def unitsDiffer(a: Schema, b: Schema): Boolean = differ(a, b) { (x, y) =>
    x.getLogicalType != null && y.getLogicalType != null &&
      (unit(x) != unit(y) || x.getObjectProp("scale") != y.getObjectProp("scale"))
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

  /**
    * Finds a value that Avro's resolver would read wrong, and gives its writer and its reader
    * schema. The resolver ignores units, and it takes the text of a decimal for its bytes.
    */
  def misread(writer: Schema, reader: Schema): Option[(Schema, Schema)] = {
    def isDecimal(schema: Schema) = schema.getLogicalType.isInstanceOf[LogicalTypes.Decimal]
    def isText(schema: Schema) = schema.getType == Schema.Type.STRING

    def find(w: Schema, r: Schema, parents: Set[String]): Option[(Schema, Schema)] = (notNull(w), notNull(r)) match {
      case (List(x), List(y)) if bothAre(Schema.Type.RECORD, x, y) =>
        if (parents(y.getFullName)) None
        else y.getFields.asScala.iterator
          .flatMap(field => Option(x.getField(field.name)).flatMap(written => find(written.schema, field.schema, parents + y.getFullName)))
          .nextOption()
      case (List(x), List(y)) if bothAre(Schema.Type.ARRAY, x, y) => find(x.getElementType, y.getElementType, parents)
      case (List(x), List(y)) if bothAre(Schema.Type.MAP, x, y) => find(x.getValueType, y.getValueType, parents)
      case (List(x), List(y)) =>
        Option.when(unitsDiffer(x, y) || isText(x) && isDecimal(y) || isDecimal(x) && isText(y))((x, y))
      case (xs, ys) =>
        (for (x <- xs.iterator; y <- ys.iterator if x.getFullName == y.getFullName; found <- find(x, y, parents)) yield found).nextOption()
    }
    find(Schema.applyAliases(writer, reader), reader, Set.empty)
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
  private def unit(schema: Schema): String = schema.getLogicalType.getName.stripPrefix("local-")
}
