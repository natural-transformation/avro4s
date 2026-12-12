package com.sksamuel.avro4s

import org.apache.avro.{Schema, SystemLimitException}
import org.apache.avro.generic.{GenericData, GenericDatumReader}
import org.apache.avro.io.{DecoderFactory, ResolvingDecoder, Decoder => AvroDecoder}
import java.util.IdentityHashMap

/** Owns the classic resolver for recursive schemas instead of entering Avro's global thread cache. */
private[avro4s] class ReleasingDatumReader[T](writer: Schema, reader: Schema, data: GenericData)
  extends GenericDatumReader[T](writer, reader, data) {
  private var checked: Schema = null
  private var recursive = false
  private var resolver: ResolvingDecoder = null

  override def setSchema(schema: Schema): Unit = {
    super.setSchema(schema)
    resolver = null
  }

  override def setExpected(schema: Schema): Unit = {
    super.setExpected(schema)
    resolver = null
    checked = null
  }

  private def recursiveExpected: Boolean = synchronized {
    val expected = getExpected
    if (!(expected eq checked)) {
      recursive = ReleasingDatumReader.recursive(expected)
      checked = expected
    }
    recursive
  }

  override def read(reuse: T, in: AvroDecoder): T =
    if (getData.isFastReaderEnabled || !recursiveExpected) super.read(reuse, in)
    else synchronized {
      val expected = getExpected
      // Same order and finally boundary as GenericDatumReader.read in Avro 1.12.2.
      // The protected virtual read preserves subclass readField/default behavior.
      SystemLimitException.beginCollectionAllocationScope()
      try {
        if (resolver == null)
          resolver = DecoderFactory.get().resolvingDecoder(Schema.applyAliases(getSchema, expected), expected, null)
        resolver.configure(in)
        val result = read(reuse, expected, resolver).asInstanceOf[T]
        resolver.drain()
        result
      } finally SystemLimitException.endCollectionAllocationScope()
    }
}

private object ReleasingDatumReader {
  def recursive(root: Schema): Boolean = {
    val states = new IdentityHashMap[Schema, java.lang.Boolean]()
    def visit(schema: Schema): Boolean = {
      val known = states.get(schema)
      if (known != null) known.booleanValue()
      else {
        states.put(schema, true)
        val cycle = schema.getType match {
          case Schema.Type.RECORD =>
            val fields = schema.getFields.iterator()
            var found = false
            while (!found && fields.hasNext) found = visit(fields.next().schema())
            found
          case Schema.Type.UNION =>
            val types = schema.getTypes.iterator()
            var found = false
            while (!found && types.hasNext) found = visit(types.next())
            found
          case Schema.Type.ARRAY => visit(schema.getElementType)
          case Schema.Type.MAP => visit(schema.getValueType)
          case _ => false
        }
        states.put(schema, false)
        cycle
      }
    }
    root != null && visit(root)
  }
}
