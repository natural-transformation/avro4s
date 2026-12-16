package com.sksamuel.avro4s

import com.sksamuel.avro4s.{DefaultFieldMapper, FieldMapper}
import com.sksamuel.avro4s.encoders.{BigDecimalEncoders, ByteIterableEncoders, CollectionEncoders, EitherEncoders, MagnoliaDerivedEncoder, OptionEncoders, PrimitiveEncoders, StringEncoders, TemporalEncoders, TupleEncoders}
import org.apache.avro.Schema
import org.apache.avro.generic.GenericRecord
import org.apache.avro.specific.SpecificRecord

/**
  * An [[Encoder]] encodes a Scala value of type T into a JVM value suitable
  * for use with Avro.
  *
  * For example, an encoder could encode a String as an instance of [[Utf8]],
  * or it could encode it as an instance of [[GenericFixed]].
  *
  * Alternatively, given a Scala enum value, the enum could be encoded
  * as an instance of [[GenericData.EnumSymbol]] or as a String.
  *
  * An encoder is invoked with an Avro schema, and a [[FieldMapper]] and returns
  * a reusable function that then encodes values of type T into Avro types.
  *
  * It is possible to configure encoders entirely through annotations, which is fine if your
  * system is self contained. But if your schemas are generated outside of avro4s, or even
  * in another language, you may need to use these "third-party" schemas to influence the
  * encoding process.
  *
  * Some encoders use the schema to determine the encoding function to return. For example, strings
  * can be encoded as [[UTF8]]s, [[GenericFixed]]s, [[ByteBuffers]] or [[java.lang.String]]s.
  * Therefore the Encoder[String] typeclass instances uses the schema to select which of these
  * implementations to use.
  *
  * Other types may not require the schema at all. For example, the default Encoder[Int] always
  * returns a java.lang.Integer regardless of any schema input.
  *
  * The second parameter to an encoder is the field mapper. This is used to derive
  * the field names used when generating record or error types. By default, the field mapper will
  * use the field names as they are defined in the type itself (from the case class).
  * However for interop with other systems you may wish to customize this, for example, by
  * writing out field names in snake_case or adding a prefix.
  */
trait Encoder[T] extends Serializable {
  self =>

  def encode(schema: Schema): T => AnyRef

  // Only derived sealed-record unions opt into the expanded right side of Either.
  private[avro4s] def isUnionEncoder: Boolean = false
  private[avro4s] def unionEncoding: Encoder.UnionType = Encoder.UnionType.Other

  /**
    * Returns a [[DirectWriter]] that writes values of T straight to an Avro binary
    * encoder, byte for byte as Avro's generic writer writes the result of
    * `encode(schema)`, without building that generic value.
    *
    * Binary and data output streams use it. JSON streams do not. The default takes
    * the generic path for every value: it prepares `encode(schema)` once and writes its
    * result with Avro's generic writer. So a custom encoder works without it.
    * The built-in encoders override it.
    *
    * An override must meet the contract described on [[DirectWriter]]: the same bytes
    * as the generic path, the same preparation errors as `encode(schema)`, thread-safe,
    * serializable when its encode functions are, and nothing written that outlives a
    * failure.
    */
  def directWriter(schema: Schema): DirectWriter[T] = new GenericFallbackWriter(this, schema)

  /**
    * Returns an [[Encoder[U]] by applying a function that maps a U
    * to an T, before encoding as an T using this encoder.
    */
  final def contramap[U](f: U => T): Encoder[U] = new Encoder[U] {
    override private[avro4s] def isUnionEncoder: Boolean = self.isUnionEncoder
    override private[avro4s] def unionEncoding: Encoder.UnionType = self.unionEncoding

    override def encode(schema: Schema): U => AnyRef = {
      val encodeT = self.encode(schema)
      u => encodeT(f(u))
    }

    override def directWriter(schema: Schema): DirectWriter[U] =
      new ContramapDirectWriter(self.directWriter(schema), f)
  }
}

object Encoder
  extends PrimitiveEncoders
    with BigDecimalEncoders
    with ByteIterableEncoders
    with CollectionEncoders
    with EitherEncoders
    with OptionEncoders
    with StringEncoders
    with TemporalEncoders
    with TupleEncoders
    with MagnoliaDerivedEncoder {

  private[avro4s] enum UnionType {
    case Other, Narrow, Int, Long, Float, Double, Time, Timestamp, Bool, Text

    // The branch of a written datum, independent of any promotions a reader
    // also accepts. A narrow box must never borrow a logical int such as date.
    def matches(schema: Schema): Boolean = this match {
      case Narrow => schema.getType == Schema.Type.INT && schema.getProp("logicalType") == null
      case Int => schema.getType == Schema.Type.INT
      case Long => schema.getType == Schema.Type.LONG
      case Float => schema.getType == Schema.Type.FLOAT
      case Double => schema.getType == Schema.Type.DOUBLE
      case Bool => schema.getType == Schema.Type.BOOLEAN
      case Text => schema.getType == Schema.Type.STRING
      case Time => schema.getProp("logicalType") match {
        case "time-millis" => schema.getType == Schema.Type.INT
        case "time-micros" | "nanos-of-the-day" => schema.getType == Schema.Type.LONG
        case _ => false
      }
      case Timestamp => schema.getType == Schema.Type.LONG && (schema.getProp("logicalType") match {
        case "timestamp-millis" | "timestamp-micros" | "timestamp-nanos" => true
        case _ => false
      })
      case Other => false
    }
  }

  /**
    * Base for a decorator that preserves the delegate's Avro representation.
    * Override encode and call super.encode to add behavior. The default direct
    * writer calls the decorated encode function too.
    */
  class Delegating[T](underlying: Encoder[T]) extends Encoder[T] {
    override def encode(schema: Schema): T => AnyRef = underlying.encode(schema)
    override private[avro4s] def isUnionEncoder: Boolean = underlying.isUnionEncoder
    override private[avro4s] def unionEncoding: UnionType = underlying.unionEncoding
  }

  /**
    * Returns an [Encoder] that encodes using the supplied function.
    */
  def apply[T](f: T => AnyRef) = new Encoder[T] {
    def encode(schema: Schema): T => AnyRef = f
  }

  /**
    * Returns an [Encoder] that encodes by simply returning the input value.
    */
  def identity[T <: AnyRef]: Encoder[T] = Encoder[T](t => t)

  def apply[T](using encoder: Encoder[T]): Encoder[T] = encoder
}
