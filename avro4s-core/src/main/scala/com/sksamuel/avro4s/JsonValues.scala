package com.sksamuel.avro4s

import com.fasterxml.jackson.core.{JsonFactory, JsonGenerator, JsonToken}
import org.apache.avro.Schema

import java.io.{InputStream, StringWriter}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.Using

/**
  * Takes JSON values of a schema from an input, one at a time, each up to its end.
  *
  * Fields that the schema does not have are left out, and so are fields that are there twice. Avro's
  * JSON decoder ends a record at the next `}`, whichever object that closes. So after such a field it
  * can read values from inside the field.
  */
private[avro4s] final class JsonValues(in: InputStream, schema: Schema) {

  // Created by the first read, because Jackson reads from the input as soon as it creates a parser.
  private lazy val parser = JsonValues.factory.createParser(in)

  /**
    * The next value, or None at the end of the input. Fails for input that is malformed or cut off.
    * The position in the input is unknown then, so this must not be called again.
    */
  def next(): Option[String] =
    Option.when(parser.nextToken() != null) {
      val json = new StringWriter
      Using.resource(JsonValues.factory.createGenerator(json))(copy(schema, _))
      json.toString
    }

  // Copies the value that starts at the current token. A value that does not fit the schema is copied
  // as it is, and Avro rejects it.
  private def copy(schema: Schema, out: JsonGenerator): Unit = (schema.getType, parser.currentToken) match {
    case (Schema.Type.RECORD, JsonToken.START_OBJECT) =>
      val copied = mutable.BitSet.empty
      copyObject(out)(JsonValues.field(schema, _).filter(field => copied.add(field.pos)).map(field => (field.name, field.schema)))
    case (Schema.Type.UNION, JsonToken.START_OBJECT) => copyObject(out)(name => Some((name, JsonValues.branch(schema, name))))
    case (Schema.Type.MAP, JsonToken.START_OBJECT) => copyObject(out)(key => Some((key, schema.getValueType)))
    case (Schema.Type.ARRAY, JsonToken.START_ARRAY) =>
      out.writeStartArray()
      while (parser.nextToken() != JsonToken.END_ARRAY) copy(schema.getElementType, out)
      out.writeEndArray()
    // As it was written. Jackson would copy it as a double, and one that is too large as a string.
    case (_, JsonToken.VALUE_NUMBER_INT | JsonToken.VALUE_NUMBER_FLOAT) => out.writeNumber(parser.getText)
    case _ => out.copyCurrentStructure(parser)
  }

  // Copies the fields of an object for which `target` gives a name and a schema.
  private def copyObject(out: JsonGenerator)(target: String => Option[(String, Schema)]): Unit = {
    out.writeStartObject()
    while (parser.nextToken() != JsonToken.END_OBJECT) {
      val found = target(parser.currentName)
      parser.nextToken()
      found match {
        case Some((name, schema)) =>
          out.writeFieldName(name)
          copy(schema, out)
        case None => parser.skipChildren()
      }
    }
    out.writeEndObject()
  }
}

private object JsonValues {

  private val factory = new JsonFactory()

  // Avro finds a field in JSON by its name, and by the aliases that it has in the writer schema.
  private def field(record: Schema, name: String): Option[Schema.Field] =
    Option(record.getField(name)).orElse(record.getFields.asScala.find(_.aliases.contains(name)))

  // For a name that is not a branch, the union itself. Its value is then copied, and the error of
  // Avro gives the name.
  private def branch(union: Schema, name: String): Schema =
    union.getTypes.asScala.find(_.getFullName == name).getOrElse(union)
}
