package com.sksamuel.avro4s.typeutils

import com.sksamuel.avro4s.{AvroAliasable, AvroDoc, AvroDocumentable, AvroEnumDefault, AvroErasedName, AvroError, AvroFixed, AvroName, AvroNameable, AvroNamespace, AvroNoDefault, AvroProp, AvroProperty, AvroSortPriority, AvroTransient, AvroUnionPosition}
import magnolia1.{CaseClass, TypeInfo}

// Most types and fields carry no annotations at all. Schema derivation asks
// for many annotation values on every derived type and field. Each lookup on
// a non-empty Seq allocates a partial function and an iterator, so every
// lookup returns early when there is nothing to search. The results are the
// same as searching an empty Seq.
class Annotations(annos: Seq[Any], inheritedAnnos: Seq[Any] = Nil) {
  private[this] val transientAnnotation: Option[AvroTransient] =
    if (annos.isEmpty) None
    else annos.collectFirst {
      case t: AvroTransient => t
    }

  def name: Option[String] =
    if (annos.isEmpty) None
    else annos.collectFirst {
      case t: AvroNameable => t.name
    }

  // `namespace` searches `annos` first and then `inheritedAnnos`.
  // That is the same as searching `annos ++ inheritedAnnos`, without building the concatenation.
  def namespace: Option[String] = {
    val own: Option[String] =
      if (annos.isEmpty) None
      else annos.collectFirst {
        case t: AvroNamespace => t.namespace
      }
    if (own.isDefined || inheritedAnnos.isEmpty) own
    else inheritedAnnos.collectFirst {
      case t: AvroNamespace => t.namespace
    }
  }

  def aliases: Seq[String] =
    if (annos.isEmpty) Nil
    else annos.collect {
      case t: AvroAliasable => t.alias
    }.filterNot(_.trim.isEmpty)

  def props: Map[String, AnyRef] =
    if (annos.isEmpty) Map.empty
    else annos.collect {
      case t: AvroProperty => (t.key, t.value.asInstanceOf[AnyRef])
    }.toMap

  def doc: Option[String] =
    if (annos.isEmpty) None
    else annos.collectFirst {
      case t: AvroDocumentable => t.doc
    }

  def transient: Boolean = transientAnnotation.isDefined

  def transientUseDefault: Boolean = transientAnnotation.exists(_.useDefault)

  def nodefault: Boolean = !annos.isEmpty && annos.collectFirst {
    case t: AvroNoDefault => t
  }.isDefined

  def erased: Boolean = !annos.isEmpty && annos.collectFirst {
    case t: AvroErasedName => t
  }.isDefined

  def error: Boolean = !annos.isEmpty && annos.collectFirst {
    case t: AvroError => t
  }.isDefined

  def noDefault: Boolean = !annos.isEmpty && annos.collectFirst {
    case t: AvroNoDefault => t
  }.isDefined

  /**
    * Returns the fixed size when a type or field is annotated with @AvroFixed
    */
  def fixed: Option[Int] =
    if (annos.isEmpty) None
    else annos.collectFirst {
      case t: AvroFixed => t.size
    }

  private def avroSortPriority: Option[Float] =
    if (annos.isEmpty) None
    else annos.collectFirst {
      case t: AvroSortPriority => t.priority
    }

  private def avroUnionPosition: Option[Float] =
    if (annos.isEmpty) None
    else annos.collectFirst {
      case t: AvroUnionPosition => 999999f - t.position
    }

  def sortPriority: Option[Float] = avroSortPriority.orElse(avroUnionPosition)

  def enumDefault: Option[Any] =
    if (annos.isEmpty) None
    else annos.collectFirst {
      case t: AvroEnumDefault => t.default
    }

}

object Annotations {

  // Shared instance for the common case of no annotations at all.
  // An Annotations is immutable, so sharing it between derivations and threads is safe.
  // It saves the instance and the IArray-to-Seq wrappers on every derived type and field.
  private val Empty: Annotations = new Annotations(Nil, Nil)

  def apply(ctx: CaseClass[_, _]): Annotations =
    if (ctx.annotations.length == 0 && ctx.inheritedAnnotations.length == 0) Empty
    else new Annotations(ctx.annotations, ctx.inheritedAnnotations)

  def apply(annos: Seq[Any]): Annotations = if (annos.isEmpty) Empty else new Annotations(annos, Nil)

  /** Same as `apply(annos: Seq[Any])`, without wrapping an empty IArray in a Seq. */
  def apply(annos: IArray[Any]): Annotations = if (annos.length == 0) Empty else new Annotations(annos, Nil)

  /** Same as `new Annotations(annos, inheritedAnnos)`, sharing one instance when both are empty. */
  def apply(annos: IArray[Any], inheritedAnnos: IArray[Any]): Annotations =
    if (annos.length == 0 && inheritedAnnos.length == 0) Empty
    else new Annotations(annos, inheritedAnnos)
}
