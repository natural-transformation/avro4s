package com.sksamuel.avro4s.decoders

import org.apache.avro.Schema

import scala.jdk.CollectionConverters.*

/** Compares the schema a field decoder was prepared with and the schema a record has for the field. */
private[decoders] object FieldSchemas {

  def isNullable(schema: Schema): Boolean = schema.getType match {
    case Schema.Type.NULL => true
    case Schema.Type.UNION => schema.getTypes.asScala.exists(_.getType == Schema.Type.NULL)
    case _ => false
  }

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
