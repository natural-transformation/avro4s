package com.sksamuel.avro4s.typeutils

import magnolia1.TypeInfo

/**
  * Extracts names and namespaces from a type.
  * Takes into consideration provided annotations.
  */
case class Names(typeInfo: TypeInfo, val annos: Annotations) {

  // Same result as typeInfo.owner.replaceAll("\\.<local .*?>", "").stripSuffix(".package"),
  // without compiling a new regex for every derived type.
  private val defaultNamespace = Names.stripLocalOwner(typeInfo.owner).stripSuffix(".package")

  // the name of the scala class without type parameters.
  // Eg, List[Int] would be List.
  private val erasedName = typeInfo.short

  // the name of the scala class with type parameters encoded,
  // Eg, List[Int] would be `List__Int`
  // Eg, Type[A, B] would be `Type__A_B`
  // this method must also take into account @AvroName on the classes used as type arguments
  private val genericName = {
    if (typeInfo.typeParams.isEmpty) {
      erasedName
    } else {
      val targs = typeInfo.typeParams.map { tparam => Names(tparam).name }.mkString("_")
      typeInfo.short + "__" + targs
    }
  }

  /**
    * Returns the record name for this type to be used when creating
    * an avro record. This method takes into account type parameters and
    * annotations.
    *
    * The general format for a record name is `resolved-name__typea_typeb_typec`.
    * That is a double underscore delimits the resolved name from the start of the
    * type parameters and then each type parameter is delimited by a single underscore.
    *
    * The name is the class name with any annotations applied, such
    * as @AvroName or @AvroNamespace, or @AvroErasedName, which, if present,
    * means the type parameters will not be included in the final name.
    */
  def name: String = annos.name match {
    // A match instead of getOrElse, whose by-name argument allocates a closure on every call.
    case Some(annotated) => annotated
    case None => if (annos.erased) erasedName else genericName
  }

  /**
    * Returns the namespace for this type to be used when creating
    * an avro record. This method takes into account @AvroNamespace.
    */
  def namespace: String = annos.namespace match {
    // A match instead of getOrElse, whose by-name argument allocates a closure on every call.
    case Some(annotated) => annotated
    case None => defaultNamespace
  }

  /**
    * Returns the full record name (namespace + name) for use in an Avro
    * record taking into account annotations and type parameters.
    */
  def fullName: String = namespace.trim() match {
    case "" => name
    case otherwise => namespace + "." + name
  }

}

object Names {
  def apply(info: TypeInfo): Names = Names(info, Annotations(Nil))

  // String.replaceAll compiles a new Pattern on every call (about 1.2 KB each).
  // Schema derivation runs once per derived type on every summon, so the
  // patterns are compiled once here. A Pattern is immutable and thread safe.
  private val LocalOwner = java.util.regex.Pattern.compile("\\.<local .*?>")
  private val IllegalNameChars = java.util.regex.Pattern.compile("[^a-zA-Z0-9_]")
  private val IllegalNamespaceChars = java.util.regex.Pattern.compile("[^a-zA-Z0-9_.]")

  /**
    * Removes every `.<local ...>` segment from a type owner, exactly like
    * `owner.replaceAll("\\.<local .*?>", "")`.
    * The regex can only match when the literal `.<local ` is present,
    * so the common case returns the owner without running the regex.
    */
  private[avro4s] def stripLocalOwner(owner: String): String =
    if (owner.contains(".<local ")) LocalOwner.matcher(owner).replaceAll("") else owner

  /**
    * Removes the characters that are not allowed in an Avro name,
    * exactly like `name.replaceAll("[^a-zA-Z0-9_]", "")`.
    * Names that are already valid are returned as they are.
    */
  private[avro4s] def sanitizeName(name: String): String =
    if (onlyAllowedChars(name, allowDot = false)) name
    else IllegalNameChars.matcher(name).replaceAll("")

  /**
    * Removes the characters that are not allowed in an Avro namespace,
    * exactly like `namespace.replaceAll("[^a-zA-Z0-9_.]", "")`.
    * Namespaces that are already valid are returned as they are.
    */
  private[avro4s] def sanitizeNamespace(namespace: String): String =
    if (onlyAllowedChars(namespace, allowDot = true)) namespace
    else IllegalNamespaceChars.matcher(namespace).replaceAll("")

  // True when every char is an ASCII letter, a digit, '_' or (when allowed) '.'.
  // Then the regexes above match nothing and replaceAll would return the input.
  private def onlyAllowedChars(s: String, allowDot: Boolean): Boolean = {
    var i = 0
    while (i < s.length) {
      val c = s.charAt(i)
      val allowed =
        (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ||
          c == '_' || (allowDot && c == '.')
      if (!allowed) return false
      i += 1
    }
    true
  }
  //  def apply[F[_], T](subtype: Subtype[F, T]): NameExtractor = NameExtractor(subtype.typeName, subtype.annotations)
  //
  //  def apply(typeName: TypeName, annos: Seq[Any]): NameExtractor = NameExtractor(TypeInfo(typeName, annos))
  //
  //  def apply[A](clazz: Class[A]): NameExtractor = NameExtractor(TypeInfo.fromClass(clazz))
}
