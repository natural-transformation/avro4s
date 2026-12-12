package com.sksamuel.avro4s.schemas

import org.apache.avro.{LogicalType, Schema}

object OffsetDateTimeLogicalType extends LogicalType("datetime-with-offset") {
  override def validate(schema: Schema): Unit = {
    super.validate(schema)
    if (schema.getType != Schema.Type.STRING) {
      throw new IllegalArgumentException("Logical type iso-datetime with offset must be backed by String")
    }
  }
}

object TimestampNanosLogicalType extends LogicalType("timestamp-nanos") {
  // Schema parsers need not preserve avro4s's singleton logical type instance.
  private[avro4s] def matches(schema: Schema): Boolean =
    schema.getType == Schema.Type.LONG && schema.getProp("logicalType") == getName

  override def validate(schema: Schema): Unit = {
    super.validate(schema)
    if (schema.getType != Schema.Type.LONG) {
      throw new IllegalArgumentException("Logical type timestamp-nanos must be backed by long")
    }
  }
}

object NanosOfTheDayLogicalType extends LogicalType("nanos-of-the-day") {
  // Schema parsers need not preserve avro4s's singleton logical type instance.
  private[avro4s] def matches(schema: Schema): Boolean =
    schema.getType == Schema.Type.LONG && schema.getProp("logicalType") == getName

  override def validate(schema: Schema): Unit = {
    super.validate(schema)
    if (schema.getType != Schema.Type.LONG) {
      throw new IllegalArgumentException("Logical type nanos-of-the-day must be backed by long")
    }
  }
}
