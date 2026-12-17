package com.sksamuel.avro4s.encoders

import com.sksamuel.avro4s.avroutils.UuidText
import com.sksamuel.avro4s.{Avro4sConfigurationException, Avro4sEncodingException, DirectWriter, Encoder, GenericFallbackWriter}
import org.apache.avro.Schema
import org.apache.avro.generic.GenericData
import org.apache.avro.util.Utf8

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.UUID

trait StringEncoders:
  given Encoder[String] = StringEncoder
  // The identity encoder, as a named object that also gives its direct writer.
  given Encoder[Utf8] = Utf8IdentityEncoder
  given Encoder[CharSequence] = StringEncoder.contramap(_.toString())
  given Encoder[UUID] = UUIDEncoder

object StringEncoder extends Encoder[String] :
  override private[avro4s] def unionEncoding = Encoder.UnionType.Text
  override def encode(schema: Schema): String => AnyRef = schema.getType match {
    case Schema.Type.STRING if schema.getObjectProp("avro.java.string") == "String" => Encoder.identity[String].encode(schema)
    case Schema.Type.STRING => UTF8StringEncoder.encode(schema)
    case Schema.Type.BYTES => ByteStringEncoder.encode(schema)
    case Schema.Type.FIXED => FixedStringEncoder.encode(schema)
    case _ => throw new Avro4sConfigurationException(s"Unsupported type for string schema: $schema")
  }

  // Mirrors encode: the same schema cases and the same preparation error.
  override def directWriter(schema: Schema): DirectWriter[String] = schema.getType match {
    case Schema.Type.STRING if schema.getObjectProp("avro.java.string") == "String" => new JavaStringDirectWriter(this, schema)
    case Schema.Type.STRING => Utf8StringDirectWriter
    case Schema.Type.BYTES => BytesStringDirectWriter
    case Schema.Type.FIXED => new FixedStringDirectWriter(schema)
    case _ => throw new Avro4sConfigurationException(s"Unsupported type for string schema: $schema")
  }

object UUIDEncoder extends Encoder[UUID] :
  override private[avro4s] def unionEncoding = Encoder.UnionType.Text
  // Writes the text of uuid.toString straight into the Utf8's byte array.
  // This skips the String and its byte array. The Utf8 has the same bytes as before.
  // It no longer caches a String, so a later utf8.toString builds one on demand.
  override def encode(schema: Schema): UUID => AnyRef = uuid => new Utf8(UuidText.toAsciiBytes(uuid))

  // The generic value is a Utf8 whatever the schema. Only a STRING schema can write it.
  override def directWriter(schema: Schema): DirectWriter[UUID] =
    if (schema.getType == Schema.Type.STRING) UuidDirectWriter
    else new GenericFallbackWriter(this, schema)

/**
  * An [[Encoder]] for Strings that encodes as avro [[Utf8]]s.
  */
object UTF8StringEncoder extends Encoder[String] :
  override def encode(schema: Schema): String => AnyRef = string => new Utf8(string)

  override def directWriter(schema: Schema): DirectWriter[String] =
    if (schema.getType == Schema.Type.STRING) Utf8StringDirectWriter
    else new GenericFallbackWriter(this, schema)

/**
  * An [[Encoder]] for Strings that encodes as [[ByteBuffer]]s.
  */
object ByteStringEncoder extends Encoder[String] :
  override def encode(schema: Schema): String => AnyRef = string =>
    ByteBuffer.wrap(string.getBytes(StandardCharsets.UTF_8))

  override def directWriter(schema: Schema): DirectWriter[String] =
    if (schema.getType == Schema.Type.BYTES) BytesStringDirectWriter
    else new GenericFallbackWriter(this, schema)

/**
  * An [[Encoder]] for Strings that encodes as [[GenericFixed]]s.
  */
object FixedStringEncoder extends Encoder[String] :
  override def encode(schema: Schema): String => AnyRef = string =>
    val bytes = string.getBytes(StandardCharsets.UTF_8)
    if (bytes.length > schema.getFixedSize)
      throw new Avro4sEncodingException(s"Cannot write string with ${bytes.length} bytes to fixed type of size ${schema.getFixedSize}")
    // The fixed value holds the UTF-8 bytes, zero padded to the fixed size.
    // This used to fill a ByteBuffer and then let GenericData.createFixed copy it into
    // a second array. Here the fresh getBytes array is used as is when it has the exact
    // size, and otherwise copied once into a padded array. The result is a
    // GenericData.Fixed with the same schema and bytes.
    val padded = if (bytes.length == schema.getFixedSize) bytes else java.util.Arrays.copyOf(bytes, schema.getFixedSize)
    new GenericData.Fixed(schema, padded)

  override def directWriter(schema: Schema): DirectWriter[String] =
    if (schema.getType == Schema.Type.FIXED) new FixedStringDirectWriter(schema)
    else new GenericFallbackWriter(this, schema)
