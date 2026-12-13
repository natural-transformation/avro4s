package com.sksamuel.avro4s.avroutils

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.sksamuel.avro4s.{CustomUnionDefault, FieldMapper}
import org.apache.avro.Schema
import org.apache.avro.Schema.Type
import org.apache.avro.util.internal.{Accessor, JacksonUtils}

import java.util.IdentityHashMap
import scala.jdk.CollectionConverters.*

/** Copy the graph once per transformation. Named references can be shared or recursive. */
private[avro4s] object SchemaCopy {
  // Persist the mapping through schema JSON and data-file headers. An Avro
  // alias would also change how Avro resolves unrelated writer schemas.
  private val OriginalName = "avro4s.originalName"

  def originalName(field: Schema.Field): String = field.getProp(OriginalName)

  def fieldFor(schema: Schema, name: String): Schema.Field = {
    val exact = schema.getField(name)
    if (exact != null && originalName(exact) == null) return exact
    // A custom mapper can exchange two names. Prefer the recorded source
    // in that case, falling back to the wire name for an explicitly named field.
    val fields = schema.getFields
    var i = 0
    while (i < fields.size) {
      val field = fields.get(i)
      if (name == originalName(field)) return field
      i += 1
    }
    exact
  }

  def apply(root: Schema, mapper: Option[FieldMapper] = None, namespace: Option[String] = None,
            error: Boolean = false): Schema = {
    val copies = new IdentityHashMap[Schema, Schema]()
    val names = new IdentityHashMap[Schema.Field, String]()

    def name(field: Schema.Field): String =
      names.computeIfAbsent(field, f => mapper.fold(f.name())(_.to(f.name())))

    def copyField(field: Schema.Field): Schema.Field = {
      val child = copy(field.schema())
      if (mapper.isEmpty) new Schema.Field(field, child)
      else {
        // Keep Avro's original default JSON, including later union branches,
        // binary strings, explicit null and the absence of a default.
        val json = mapDefault(field.schema(), Accessor.defaultValue(field), name)
        val result = Accessor.createField(name(field), child, field.doc(), json, true, field.order())
        field.aliases().asScala.foreach(result.addAlias)
        result.addAllProps(field)
        if (result.name() != field.name() && originalName(field) == null)
          result.addProp(OriginalName, field.name())
        result
      }
    }

    def copy(source: Schema): Schema = {
      val previous = copies.get(source)
      if (previous != null) return previous
      def ns = namespace.getOrElse(source.getNamespace)
      val result = source.getType match {
        case Type.RECORD =>
          val record = Schema.createRecord(source.getName, source.getDoc, ns, source.isError || (error && (source eq root)))
          // Install the shell before descending into fields that can refer back to it.
          copies.put(source, record)
          record.setFields(source.getFields.asScala.map(copyField).asJava)
          record
        case Type.ENUM =>
          Schema.createEnum(source.getName, source.getDoc, ns, source.getEnumSymbols, source.getEnumDefault)
        case Type.FIXED => Schema.createFixed(source.getName, source.getDoc, ns, source.getFixedSize)
        case Type.UNION => Schema.createUnion(source.getTypes.asScala.map(copy).asJava)
        case Type.ARRAY => Schema.createArray(copy(source.getElementType))
        case Type.MAP => Schema.createMap(copy(source.getValueType))
        case _ => return source
      }
      source.getType match {
        case Type.RECORD | Type.ENUM | Type.FIXED =>
          source.getAliases.asScala.foreach(alias => result.addAlias(alias, ""))
        case _ =>
      }
      result.addAllProps(source)
      // Copying the logicalType property alone leaves getLogicalType null.
      if (source.getLogicalType != null) source.getLogicalType.addToSchema(result)
      copies.put(source, result)
      result
    }

    copy(root)
  }

  // A mapped SchemaFor can be used as a child of a derived field. Keep the
  // union marker for branch ordering while remapping its record contents.
  def mapValue(source: Schema, value: AnyRef, mapper: FieldMapper): AnyRef = {
    def mapped(v: AnyRef): AnyRef =
      JacksonUtils.toObject(mapDefault(source, JacksonUtils.toJsonNode(v), f => mapper.to(f.name())))
    value match {
      case record: CustomUnionDefault =>
        record.copy(value = mapped(record.value).asInstanceOf[java.util.Map[String, Any]])
      case _: java.util.Map[?, ?] | _: java.util.Collection[?] => mapped(value)
      case _ => value
    }
  }

  private def mapDefault(schema: Schema, node: JsonNode, name: Schema.Field => String): JsonNode =
    if (node == null || !node.isContainerNode) node
    else schema.getType match {
      case Type.UNION =>
        schema.getTypes.asScala.find(_.isValidDefault(node)).map(mapDefault(_, node, name)).getOrElse(node)
      case Type.ARRAY if node.isArray =>
        val result = JsonNodeFactory.instance.arrayNode()
        node.elements().asScala.foreach(element => result.add(mapDefault(schema.getElementType, element, name)))
        result
      case Type.MAP | Type.RECORD if node.isObject =>
        val result = JsonNodeFactory.instance.objectNode()
        node.properties().asScala.foreach { entry =>
          val key = entry.getKey
          if (schema.getType == Type.MAP)
            result.set[JsonNode](key, mapDefault(schema.getValueType, entry.getValue, name))
          else {
            val field = schema.getField(key)
            if (field == null) result.set[JsonNode](key, entry.getValue)
            else result.set[JsonNode](name(field), mapDefault(field.schema(), entry.getValue, name))
          }
        }
        result
      case _ => node
    }
}
