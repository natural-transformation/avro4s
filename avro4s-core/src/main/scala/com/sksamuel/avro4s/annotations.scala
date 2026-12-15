package com.sksamuel.avro4s

import com.fasterxml.jackson.databind.JsonNode
import scala.annotation.StaticAnnotation

case class AvroAlias(override val alias: String) extends AvroAliasable

trait AvroAliasable extends AvroFieldReflection {
  val alias: String
}

case class AvroNoDefault() extends StaticAnnotation

/** Represent a Scala enum as a union of records so that case parameters survive.
  * This changes its Avro schema and requires a separate migration for old symbols.
  */
case class AvroUnion() extends StaticAnnotation

case class AvroDoc(override val doc: String) extends AvroDocumentable

trait AvroDocumentable extends AvroFieldReflection {
  val doc: String
}

/**
  * [[AvroFixed]] overrides the schema type for a field or a value class
  * so that the schema is set to org.apache.avro.Schema.Type.FIXED
  * rather than whatever the default would be.
  *
  * This annotation can be used in the following ways:
  *
  * - On a field, eg case class `Foo(@AvroField(10) name: String)`
  * which results in the field `name` having schema type FIXED with
  * a size of 10.
  *
  * - On a value type, eg `@AvroField(7) case class Foo(name: String) extends AnyVal`
  * which results in all usages of the value type having schema
  * FIXED with a size of 7 rather than the default.
  */
case class AvroFixed(override val size: Int) extends AvroFixable

trait AvroFixable extends AvroFieldReflection {
  val size: Int
}

/**
  * [[AvroName]] allows the name used by Avro to be different
  * from what is defined in code.
  *
  * For example, if a case class defines a field z, such as
  * `case class Foo(z: String)` then normally this will be
  * serialized as an entry 'z' in the Avro Record.
  *
  * However, if the field is annotated such as
  * `case class Foo(@AvroName("x") z: String)` then the entry
  * in the Avro Record will be for 'x'.
  *
  * Similarly for deserialization, if a field is annotated then
  * the name that is looked up in the avro record will be the
  * annotated name and not the field name in Scala.
  *
  * The second example is with classes. If a class is annotated
  * with @AvroName then the name used in the record schema
  * will not be the classname but the annotated value.
  *
  * For two named alternatives, [[EitherCodec.byName]] uses these schema
  * names to bind Left and Right. The default 5.x Either codec assigns its
  * two branch schemas by position, even when their names are reversed.
  *
  */
case class AvroName(override val name: String) extends AvroNameable

class AvroTransient(val useDefault: Boolean = false) extends StaticAnnotation with Product with Serializable {
  def this() = this(false)

  override def productArity: Int = 0
  override def productElement(n: Int): Any = throw new IndexOutOfBoundsException(n.toString)
  override def productElementName(n: Int): String = throw new IndexOutOfBoundsException(n.toString)
  override def productIterator: Iterator[Any] = Iterator.empty
  override def productElementNames: Iterator[String] = Iterator.empty
  override def productPrefix: String = "AvroTransient"
  override def canEqual(that: Any): Boolean = that.isInstanceOf[AvroTransient]
  override def equals(that: Any): Boolean = that match {
    case t: AvroTransient => t.canEqual(this) && useDefault == t.useDefault
    case _ => false
  }
  override def hashCode(): Int = java.lang.Boolean.hashCode(useDefault)
  override def toString: String = if (useDefault) "AvroTransient(true)" else "AvroTransient()"

  def copy(): AvroTransient = new AvroTransient(useDefault)
  def copy(useDefault: Boolean): AvroTransient = new AvroTransient(useDefault)
  def copy$default$1(): Boolean = useDefault
  def _1: Boolean = useDefault
}

object AvroTransient extends scala.deriving.Mirror.Product {
  type MirroredMonoType = AvroTransient
  type MirroredType = AvroTransient
  type MirroredLabel = "AvroTransient"
  type MirroredElemTypes = EmptyTuple
  type MirroredElemLabels = EmptyTuple

  def apply(): AvroTransient = new AvroTransient(false)
  def apply(useDefault: Boolean): AvroTransient = new AvroTransient(useDefault)
  def unapply(t: AvroTransient): Boolean = t != null
  override def toString: String = "AvroTransient"
  def fromProduct(p: Product): AvroTransient = new AvroTransient(false)
}

trait AvroNameable extends AvroFieldReflection {
  val name: String
}

case class AvroNamespace(override val namespace: String) extends AvroNamespaceable

trait AvroNamespaceable extends AvroFieldReflection {
  val namespace: String
}

case class AvroProp(override val key: String, override val value: String | JsonNode) extends AvroProperty

trait AvroProperty extends AvroFieldReflection {
  val key: String
  val value: String | JsonNode
}

/**
  * This annotation is used to disable generics in the encoding
  * of a record's name.
  *
  * Normally, the record name for a generic type is the name of the
  * raw type, plus the actual type parameters. For example, a class Foo
  * with type parameters Int and Boolean, would have a generated name of
  * `Foo__Int_Boolean`
  *
  * When this annotation is present on a type, the name used in the
  * schema will simply be the raw type, eg `Foo`.
  */
case class AvroErasedName() extends AvroFieldReflection


sealed trait AvroFieldReflection extends StaticAnnotation {
  private def getClassFields(clazz: Class[_]): Map[String, Any] = {
    val fields = clazz.getDeclaredFields.map(field => {
      field setAccessible true
      field.getName -> field.get(this)
    }).toMap
    if(clazz.getSuperclass != null){
      fields ++ getClassFields(clazz.getSuperclass)
    }
    fields
  }

  def getAllFields = getClassFields(this.getClass)
}

case class AvroSortPriority(priority: Float) extends AvroFieldReflection

case class AvroEnumDefault(default: Any) extends StaticAnnotation

case class AvroUnionPosition(position: Int) extends StaticAnnotation

/**
  * Use this annotation to indicate that a record type should be generated as an avro error type.
  */
case class AvroError() extends StaticAnnotation

case class AvroScalePrecision(scale: Int, precision: Int) extends StaticAnnotation
