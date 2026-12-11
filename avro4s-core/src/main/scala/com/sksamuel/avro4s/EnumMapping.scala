package com.sksamuel.avro4s

/**
  * Which symbol of an Avro enum stands for which case object of a sealed trait, or case of a Scala 3
  * enum. Choose one of them with [[EnumCodec]].
  *
  * Only the application knows which of them its data needs. A schema does not say it, so avro4s never
  * chooses one by looking at the symbols of a schema.
  */
enum EnumMapping {

  /**
    * A symbol stands for the case with that name, or with that `@AvroAlias`. The name of a case is its
    * `@AvroName`, if it has one. The order of the symbols does not matter. To read a symbol without a
    * case is an error, or gives the default value of the field that it is in. It is always an error if the
    * schema has no symbol for any of the cases. To write a case without a symbol is an error.
    *
    * With a reader schema, Avro matches the symbols before avro4s sees them: by name too, but without
    * the aliases.
    */
  case ByName

  /**
    * The first symbol stands for the first case, and so on, whatever their names are. The cases have the
    * order of the symbols in the derived schema, `AvroSchema[T]`. (Not in an enum that extends
    * `java.lang.Enum`: there, the `@AvroSortPriority` of a case counts, but the derived schema ignores it.)
    *
    * This is what the derived codecs of avro4s 5.x do. (Before 5.2.1, they ignored the annotations on the
    * cases of a Scala 3 enum.) With a schema that has the symbols in another order, or new symbols among
    * them, values are read and written as other values, without an error.
    *
    * Use it only for data that avro4s wrote by position, with an enum that has the same cases in the same
    * order as in the program that wrote it. Give no reader schema, or the schema that the data was written
    * with. With any other, Avro has already matched the symbols by name. To convert such data, see
    * "Old enum data" in the README.
    */
  case LegacyPositional
}
