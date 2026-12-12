package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sDecodingException, Decoder, DirectReader, Encoder, GenericValueReader}
import com.sksamuel.avro4s.avroutils.SchemaHelper
import com.sksamuel.avro4s.typeutils.{Annotations, Names}
import magnolia1.SealedTrait
import org.apache.avro.Schema
import org.apache.avro.generic.GenericContainer
import org.apache.avro.io.{Decoder => AvroDecoder}

object TypeUnions {

  /** Marks a schema name that has no subtype decoder. It is never applied. */
  private val NotFound: Any => Nothing = _ => throw new IllegalStateException("unreachable")

  /**
    * Builds an [[Decoder]] for a sealed trait enum.
    */
  def decoder[T](ctx: SealedTrait[Decoder, T]): Decoder[T] = new Decoder[T] {
    override private[avro4s] def isUnionDecoder: Boolean = true

    override def decode(schema: Schema): Any => T = {
      require(schema.isUnion)

      val decodersByName = ctx.subtypes.map { st =>
        val annos: Annotations = new Annotations(st.annotations, st.inheritedAnnotations)
        val names = Names(st.typeInfo, annos)
        val subschema = SchemaHelper.extractTraitSubschema(names.fullName, schema)
        names.fullName -> st.typeclass.decode(subschema)
      }.toMap

      { value => decodeValue(decodersByName, value) }
    }

    /**
      * Reads the branch index and then the branch.
      *
      * A RECORD, ENUM or FIXED branch whose full name is a subtype's name is read with
      * that subtype's direct reader: on the generic path its value is a container that
      * `decode` matches by that same name. Every other branch reads the generic value and
      * applies the same matching as `decode`, so it fails or succeeds exactly as before.
      *
      * Preparation follows `decode`: the same steps per subtype, in the same order. Each
      * subtype is prepared once, as a direct reader when its branch is read directly and
      * as a decode function otherwise.
      *
      * A union falls back as a whole when Avro converts the logical type of one of its branches.
      * The converted value can be anything, also a record that another subtype decodes.
      */
    override def directReader(schema: Schema): DirectReader[T] =
      if (!schema.isUnion || convertsBranch(schema)) super.directReader(schema)
      else {
        // Plain arrays instead of the maps of `decode`: preparation runs once per stream.
        // `readers(i)` is the direct reader of subtype i, or null when `decodes(i)` holds its
        // decode function instead.
        val subtypes = ctx.subtypes
        val names = new Array[String](subtypes.length)
        val readers = new Array[DirectReader[T]](subtypes.length)
        val decodes = new Array[Any => T](subtypes.length)
        var i = 0
        while (i < subtypes.length) {
          val st = subtypes(i)
          val annos: Annotations = new Annotations(st.annotations, st.inheritedAnnotations)
          names(i) = Names(st.typeInfo, annos).fullName
          val subschema = SchemaHelper.extractTraitSubschema(names(i), schema)
          if (readsDirectly(subschema, names(i), schema)) readers(i) = st.typeclass.directReader(subschema).asInstanceOf[DirectReader[T]]
          else decodes(i) = st.typeclass.decode(subschema).asInstanceOf[Any => T]
          i += 1
        }
        // The generic matching of `decode`, for branches that are not read directly. It sees
        // every subtype name, as `decode` does. A name read directly is never looked up there:
        // its branch is the only branch with that name, and it is read directly.
        lazy val genericDecode: Any => T = {
          val decodersByName: Map[String, Any => T] =
            names.indices.map(j => names(j) -> (if (readers(j) != null) Unreachable else decodes(j))).toMap
          value => decodeValue(decodersByName, value)
        }
        val branches = schema.getTypes
        val branchReaders = new Array[DirectReader[T]](branches.size)
        var b = 0
        while (b < branches.size) {
          val branch = branches.get(b)
          // The last subtype with this name, as `toMap` in `decode` keeps the last one.
          val j = names.lastIndexOf(branch.getFullName)
          branchReaders(b) = if (j >= 0 && readers(j) != null) readers(j) else new GenericBranchReader[T](branch, genericDecode)
          b += 1
        }
        new UnionDirectReader[T](branchReaders)
      }
  }

  /** The value matching of `decode`, shared with the generic branches of the direct reader. */
  private def decodeValue[T](decodersByName: Map[String, Any => T], value: Any): T =
    value match {
      case container: GenericContainer =>
        val schemaName = container.getSchema.getFullName
        // `getOrElse` with a constant default allocates nothing.
        // `get(...).fold(...)` allocated an Option and two closures for every value.
        // A sentinel marks a missing name, so even a null prepared decoder behaves as before.
        val decode = decodersByName.getOrElse(schemaName, NotFound)
        if (decode eq NotFound) {
          val schemaNames = decodersByName.keys.toSeq.sorted.mkString("[", ", ", "]")
          throw new Avro4sDecodingException(s"Could not find schema $schemaName in type union schemas $schemaNames", value)
        }
        decode.apply(container)
      case _ => throw new Avro4sDecodingException(s"Unsupported type $value in type union decoder", value)
    }

  /** Marks a name that is read directly. See `directReader`. */
  private val Unreachable: Any => Nothing = _ => throw new IllegalStateException("unreachable")

  private def convertsBranch(union: Schema): Boolean = {
    val branches = union.getTypes
    var b = 0
    while (b < branches.size && !DirectReader.hasConversion(branches.get(b))) b += 1
    b < branches.size
  }

  /**
    * True when the subtype's branch is read with its direct reader: a RECORD, ENUM or FIXED
    * branch of this union that carries the subtype's name. Only such a branch's generic value
    * is a container that `decode` matches to this subtype.
    */
  private def readsDirectly(subschema: Schema, fullName: String, union: Schema): Boolean = {
    val tpe = subschema.getType
    val index = union.getIndexNamed(fullName)
    (tpe == Schema.Type.RECORD || tpe == Schema.Type.ENUM || tpe == Schema.Type.FIXED) &&
      index != null && (union.getTypes.get(index) eq subschema)
  }
}

/** Reads the branch index, then the branch. */
private final class UnionDirectReader[T](branches: Array[DirectReader[T]]) extends DirectReader[T] {
  override def read(in: AvroDecoder): T = branches(GenericValueReader.unionIndex(in, branches.length)).read(in)
}

/** Reads the branch as a generic value and decodes it like the union's generic decode function. */
private final class GenericBranchReader[T](branch: Schema, decode: Any => T) extends DirectReader[T] {
  private val generic = new GenericValueReader(branch)

  override def read(in: AvroDecoder): T = {
    val value = generic.read(in)
    DirectReader.guard(decode(value))
  }
}
