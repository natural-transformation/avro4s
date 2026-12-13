package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.Decoder
import magnolia1.CaseClass
import org.apache.avro.generic.IndexedRecord

import java.lang.reflect.{Field, TypeVariable}
import scala.deriving.Mirror
import scala.reflect.NameTransformer
import scala.util.control.NonFatal

/**
  * Builds a decoded case class without an intermediate values array or tuple.
  *
  * Magnolia's `rawConstruct(values)` is `mirror.fromProduct(Tuple.fromArray(values))`.
  * That costs the values array plus a TupleN copy of it (or a cloned array above 22 fields).
  * When we hold the case class mirror ourselves, we can hand `fromProduct` a small
  * [[RecordFieldsProduct]] that decodes field `i` when the mirror asks for element `i`.
  */
private[avro4s] object RecordConstruction {

  // Magnolia 1.3 keeps the mirror in the private field `product` of its ProductCaseClass.
  // It has no accessor, so we read it once by reflection. The field is looked up once
  // per class loader. When the lookup fails (another Magnolia version, a hand-written
  // CaseClass, a restricted runtime), the decoder keeps using `rawConstruct`.
  private val productCaseClassName = "magnolia1.CaseClassDerivation$ProductCaseClass"

  private val productField: Field = try {
    val field = Class.forName(productCaseClassName).getDeclaredField("product")
    if (classOf[Mirror.Product].isAssignableFrom(field.getType)) {
      field.setAccessible(true)
      field
    } else null
  } catch {
    case NonFatal(_) | _: LinkageError => null
  }

  // The Scala 3 compiler names the parameter of a `fromProduct` that it generates `x$0`.
  // A hand-written `fromProduct` carries the name that its author chose.
  // Should a later compiler pick another name, decoding falls back to `rawConstruct`.
  private val generatedParameterName = "x$0"

  // Whether a mirror class has a compiler-generated `fromProduct`. It is looked up once per
  // class, because derivation may run for every message and reflection copies method objects.
  // ClassValue is thread-safe and does not keep the class alive. A failing lookup counts
  // as "not generated", so the decoder keeps using `rawConstruct`.
  private val hasGeneratedFromProduct = new ClassValue[java.lang.Boolean] {
    override def computeValue(mirrorClass: Class[?]): java.lang.Boolean =
      try mirrorClass.getMethods.exists { method =>
        method.getName == "fromProduct" && !method.isBridge && method.getParameterCount == 1 &&
          method.getParameters()(0).getName == generatedParameterName
      } catch {
        case NonFatal(_) | _: LinkageError => false
      }
  }

  // Only a generated `fromProduct`, and the one of the tuple mirror, is known to read the
  // elements 0 until arity once each, in order. Hand-written code may match on a TupleN, read
  // an element twice or keep the product. It still gets the tuple that `rawConstruct` builds.
  private def readsEachElementOnce(mirror: Mirror.Product): Boolean =
    mirror.isInstanceOf[scala.runtime.TupleMirror] || hasGeneratedFromProduct.get(mirror.getClass)

  /**
    * Returns the mirror that Magnolia derived for this case class, or null when it is not available.
    * Only Magnolia's own ProductCaseClass is trusted: its mirror is the one `rawConstruct` uses.
    * Only a mirror with a compiler-generated `fromProduct` is returned, so constructing
    * through it yields exactly the same value.
    */
  def mirrorOf(ctx: magnolia1.CaseClass[?, ?]): Mirror.Product =
    if (productField == null || ctx.getClass.getName != productCaseClassName) null
    else try {
      val mirror = productField.get(ctx).asInstanceOf[Mirror.Product]
      if (mirror != null && readsEachElementOnce(mirror)) mirror else null
    } catch {
      case NonFatal(_) => null
    }

  // Magnolia erases Param.PType. Check the actual accessor once at preparation
  // for a bare transient. Checking absentValue would reject custom Option
  // decoders and accept e.g. an Option decoder mapped to a String.
  def acceptsNone[T](ctx: CaseClass[Decoder, T], param: CaseClass.Param[Decoder, T]): Boolean = {
    if (productField != null && ctx.getClass.getName == productCaseClassName) {
      try {
        val mirror = productField.get(ctx)
        val record = mirror.getClass.getMethod("fromProduct", classOf[Product]).getReturnType
        val field = record.getDeclaredMethod(NameTransformer.encode(param.label))
        if (!field.getReturnType.isInstance(None)) return false
        field.getGenericReturnType match {
          case variable: TypeVariable[?] =>
            // A field declared as A can have Object as its erased return type.
            val index = record.getTypeParameters.indexWhere(_ == variable)
            if (index >= 0 && ctx.typeInfo.typeParams.iterator.drop(index).nextOption().exists(_.full == "scala.Option"))
              return true
          case _ => return true
        }
      } catch {
        case NonFatal(_) | _: LinkageError => ()
      }
    }
    // Unknown mirror or an unresolved type parameter. Never execute a
    // user-supplied decoder or mapping to find out what it returns.
    param.typeclass.isInstanceOf[OptionDecoder[?]]
  }
}

/**
  * A read-once [[Product]] view of a record, given to `Mirror.Product.fromProduct`.
  *
  * Element `n` is decoded on demand by the n-th field decoder. The compiler-generated
  * `fromProduct` of a case class reads elements 0 until arity exactly once each, in order,
  * as constructor arguments. Other mirrors never get this view, see [[RecordConstruction]].
  * So fields are decoded in the same order as by `RecordDecoder`'s array loop, and the first
  * failing field throws the same exception before anything is constructed. One exception
  * differs: a value of the wrong class, for example from a custom decoder,
  * already fails in the constructor's cast, before later fields are decoded.
  * The instance lives only for one decode call and is never shared, so it is thread-safe.
  */
private[decoders] final class RecordFieldsProduct[T](record: IndexedRecord,
                                                     decoders: Array[FieldDecoder[T]]) extends Product {
  override def productArity: Int = decoders.length
  override def productElement(n: Int): Any = decoders(n).decode(record)
  // This view is not a value: it is never compared with anything.
  override def canEqual(that: Any): Boolean = false
}
