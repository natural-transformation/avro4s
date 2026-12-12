package com.sksamuel.avro4s

import org.apache.avro.{Conversion, LogicalType, Schema}
import org.apache.avro.generic.GenericData
import org.apache.avro.io.{DatumReader, FastReaderBuilder}

import java.lang.ref.{ReferenceQueue, WeakReference}
import java.util.concurrent.ConcurrentHashMap

/**
  * Reads like `GenericData.get`, with the settings and conversions that were made there, but lets go of
  * the schemas that it has read with.
  *
  * Avro's `FastReaderBuilder` keeps a reader for each reader schema that it has seen. The keys of that
  * cache are weak, but each reader holds on to its own schema, so neither is ever freed. That is a memory
  * leak for a program that reads each file or message with a schema object of its own. See
  * https://issues.apache.org/jira/browse/AVRO-4253
  *
  * Here each reader schema has a builder of its own, which is held weakly. So streams with the same schema
  * object share their readers, until the garbage collector frees them.
  */
private[avro4s] object ReleasingData extends GenericData {

  private val freedKeys = new ReferenceQueue[Schema]
  private val builders = new ConcurrentHashMap[Key, WeakReference[FastReaderBuilder]]

  /** Finds a schema by its identity, like Avro does, and does not keep it in memory. */
  private final class Key(schema: Schema) extends WeakReference[Schema](schema, freedKeys) {
    override val hashCode: Int = System.identityHashCode(schema)
    override def equals(other: Any): Boolean = other match {
      case key: Key => (key eq this) || Option(key.get).exists(refersTo)
      case _ => false
    }
  }

  // Two threads may both make a builder for one schema. Both builders work, and one of them is kept.
  private def builder(readerSchema: Schema): FastReaderBuilder = {
    val key = new Key(readerSchema)
    Option(builders.get(key)).flatMap(reference => Option(reference.get)).getOrElse {
      Iterator.continually(freedKeys.poll()).takeWhile(_ != null).foreach(builders.remove)
      // Avro uses the builder's data model to read record-valued defaults.
      // Passing the singleton here would put those schemas back in its cache.
      val newBuilder = new FastReaderBuilder(this)
      builders.put(key, new WeakReference(newBuilder))
      newBuilder
    }
  }

  // A JSON stream puts its schema in a new array schema, so an array shares the builder of its elements.
  private def shared(readerSchema: Schema): Schema =
    if (readerSchema.getType == Schema.Type.ARRAY) readerSchema.getElementType else readerSchema

  private val fastReaders = new FastReaderBuilder(this) {
    override def createDatumReader[D](writerSchema: Schema, readerSchema: Schema): DatumReader[D] =
      builder(shared(readerSchema)).createDatumReader(writerSchema, readerSchema)
  }

  override def createDatumReader(writer: Schema, reader: Schema): DatumReader[?] =
    new ReleasingDatumReader[Any](writer, reader, this)

  override def getFastReaderBuilder: FastReaderBuilder = fastReaders

  // Without this, Avro would read slowly, because it does so for each class that extends GenericData.
  override def isFastReaderEnabled: Boolean = GenericData.get.isFastReaderEnabled

  override def getConversionFor[T](logicalType: LogicalType): Conversion[T] = GenericData.get.getConversionFor(logicalType)
}
