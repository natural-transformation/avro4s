package com.sksamuel.avro4s.encoders

/**
  * Encoding functions for the JVM primitives that reuse the box they are given.
  *
  * A Scala function `Int => AnyRef` erases to `apply(Object): Object`. A plain
  * lambda such as `a => Integer.valueOf(a)` unboxes its argument and then boxes
  * it again. Record fields always arrive boxed, because Magnolia reads them with
  * `productElement`. Elements of Scala collections and options are boxed as well.
  * So the second box is waste: 16 B per Int or Float, 24 B per Long or Double.
  *
  * These functions are written against the erased signature instead. When the
  * argument is already a box of the right class, they return it unchanged.
  * Boxes are immutable, so sharing one between the input and the output is safe.
  * The encoded value has the same class and the same value as a new box.
  *
  * Any other input (null, or a wrong type that slipped through an unchecked cast)
  * is unboxed and boxed, like a plain lambda does. So it gives the same result or
  * the same exception.
  *
  * The type `Any => AnyRef` is a subtype of `Int => AnyRef`, because functions are
  * contravariant in their argument. So no cast is needed where they are used.
  */
private[avro4s] object PrimitiveBoxes {

  object IntBox extends (Any => AnyRef) with Serializable {
    def apply(value: Any): AnyRef = value match {
      case boxed: java.lang.Integer => boxed
      case other => java.lang.Integer.valueOf(other.asInstanceOf[Int])
    }
  }

  object LongBox extends (Any => AnyRef) with Serializable {
    def apply(value: Any): AnyRef = value match {
      case boxed: java.lang.Long => boxed
      case other => java.lang.Long.valueOf(other.asInstanceOf[Long])
    }
  }

  object ShortBox extends (Any => AnyRef) with Serializable {
    def apply(value: Any): AnyRef = value match {
      case boxed: java.lang.Short => boxed
      case other => java.lang.Short.valueOf(other.asInstanceOf[Short])
    }
  }

  object ByteBox extends (Any => AnyRef) with Serializable {
    def apply(value: Any): AnyRef = value match {
      case boxed: java.lang.Byte => boxed
      case other => java.lang.Byte.valueOf(other.asInstanceOf[Byte])
    }
  }

  object DoubleBox extends (Any => AnyRef) with Serializable {
    def apply(value: Any): AnyRef = value match {
      case boxed: java.lang.Double => boxed
      case other => java.lang.Double.valueOf(other.asInstanceOf[Double])
    }
  }

  object FloatBox extends (Any => AnyRef) with Serializable {
    def apply(value: Any): AnyRef = value match {
      case boxed: java.lang.Float => boxed
      case other => java.lang.Float.valueOf(other.asInstanceOf[Float])
    }
  }

  // Boolean.valueOf never allocates. This function only skips the unbox/rebox work.
  object BooleanBox extends (Any => AnyRef) with Serializable {
    def apply(value: Any): AnyRef = value match {
      case boxed: java.lang.Boolean => boxed
      case other => java.lang.Boolean.valueOf(other.asInstanceOf[Boolean])
    }
  }
}
