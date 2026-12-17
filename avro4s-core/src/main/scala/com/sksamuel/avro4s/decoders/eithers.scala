package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.{Avro4sConfigurationException, Avro4sDecodingException, Decoder, DirectReader, Encoder, GenericValueReader, TypeGuardedDecoding}
import com.sksamuel.avro4s.avroutils.SchemaHelper
import org.apache.avro.{AvroRuntimeException, Schema}
import org.apache.avro.generic.GenericData
import org.apache.avro.io.{Decoder as AvroDecoder}

trait EitherDecoders:
  given eitherDecoder[A, B](using leftDecoder: Decoder[A],
                            leftGuard: TypeGuardedDecoding[A],
                            rightDecoder: Decoder[B],
                            rightGuard: TypeGuardedDecoding[B]): Decoder[Either[A, B]] =
    prepareEither[A, B](ordered = false)

  private[avro4s] def prepareEither[A, B](ordered: Boolean)(using leftDecoder: Decoder[A],
      leftGuard: TypeGuardedDecoding[A], rightDecoder: Decoder[B], rightGuard: TypeGuardedDecoding[B]): Decoder[Either[A, B]] =
    new Decoder[Either[A, B]] {

    private val native = leftGuard.isInstanceOf[TypeGuardedDecoding.Native[?]] &&
      rightGuard.isInstanceOf[TypeGuardedDecoding.Native[?]]

    private def branches(schema: Schema): SchemaHelper.EitherBranches =
      SchemaHelper.bindEither(schema, leftDecoder.isUnionDecoder, rightDecoder.isUnionDecoder,
        if (native && !ordered) leftDecoder.unionDecoding else Encoder.UnionType.Other,
        if (native && !ordered) rightDecoder.unionDecoding else Encoder.UnionType.Other)

    // A hand-written wrapper can hide its representation. Retain the 5.x
    // guard order for a plain numeric match on the opposite branch. A
    // timestamp still belongs to its own branch even though it uses a long.
    // Only the built-in Long guard opts in, so mapped guards keep their int.
    private def exactOnly(own: Decoder[?], guard: TypeGuardedDecoding[?], peer: Decoder[?], opposite: Schema): Boolean =
      native && !ordered && peer.unionDecoding == Encoder.UnionType.Other &&
        (own.unionDecoding == Encoder.UnionType.Double || own.unionDecoding == Encoder.UnionType.Float ||
          (own.unionDecoding == Encoder.UnionType.Long && guard.isInstanceOf[TypeGuardedDecoding.LongGuard])) &&
        own.unionDecoding.matches(opposite) && opposite.getProp("logicalType") == null

    // A custom guard or a flattened union can have different dispatch rules.
    // Logical conversions can change the datum too.
    private def useAvro(left: Schema, right: Schema): Boolean =
      leftGuard.acceptsAvroBranch(left, rightGuard) && rightGuard.acceptsAvroBranch(right, leftGuard) &&
        !exactOnly(leftDecoder, leftGuard, rightDecoder, right) && !exactOnly(rightDecoder, rightGuard, leftDecoder, left) &&
        !DirectReader.hasConversion(left) && !DirectReader.hasConversion(right)

    override def directReader(schema: Schema): DirectReader[Either[A, B]] = {
      require(schema.isUnion)
      val bound = branches(schema)
      if (useAvro(bound.left, bound.right)) {
        val left = leftDecoder.directReader(bound.left)
        val right = rightDecoder.directReader(bound.right)
        val leftIndex = bound.leftIndex
        new DirectReader[Either[A, B]] {
          override def read(in: AvroDecoder): Either[A, B] =
            if (GenericValueReader.unionIndex(in, 2) == leftIndex) Left(left.read(in)) else Right(right.read(in))
        }
      } else super.directReader(schema)
    }

    override def decode(schema: Schema): Any => Either[A, B] = {
      require(schema.isUnion)

      val bound = branches(schema)
      dispatch(schema, bound.left, bound.right, bound.leftIndex, 1 - bound.leftIndex,
        leftDecoder.decode(bound.left), rightDecoder.decode(bound.right))
    }

    // RawField identifies logical alternatives before changing storage.
    // An adapted decimal can share the physical name of an unmatched bytes
    // alternative, so look up the datum in the original writer union.
    override private[avro4s] def decodeRaw(field: FieldSchemas.RawField): Any => Either[A, B] = field.branches match {
      case List(first, second) if field.prepared.getTypes.size == 2 =>
        val bound = branches(field.prepared)
        val (left, right) = if (bound.leftIndex == 0) (first, second) else (second, first)
        def index(branch: FieldSchemas.RawField): Int =
          if (!branch.matched || branch.hasAlternatives) -1
          else if (!field.written.isUnion) 0
          else field.written.getIndexNamed(branch.written.getFullName).intValue

        def prepare[T](decoder: Decoder[T], branch: FieldSchemas.RawField): Any => T =
          try decoder.decodeRaw(branch) catch {
            // A different unit on an unused branch must not lose the present
            // value. Invalid layouts and ordinary preparation errors stay eager.
            case ex: Avro4sConfigurationException if branch.requiresWriterUnits => _ => throw ex
          }

        val readLeft = prepare(leftDecoder, left)
        val readRight = prepare(rightDecoder, right)
        val read = dispatch(field.written, left.schema, right.schema, index(left), index(right), readLeft, readRight)
        // A logical side can consume more than one physical writer branch.
        // Only built-in guards can use this extra branch information.
        if (!native || !(left.hasAlternatives || right.hasAlternatives)) read
        else {
          case value if left.acceptsAlternative(value) => Left(readLeft(value))
          case value if right.acceptsAlternative(value) => Right(readRight(value))
          case value => read(value)
        }
      case _ => decode(field.schema)
    }

    // Custom guards and opaque numeric pairs go straight to the guards.
    // Otherwise prefer the writer index, then a matched raw branch over an
    // unmatched one. Finally try the guards left to right. A widening guard
    // yields to a more specific match, but Long wins an unresolved int over
    // Float or Double. An int without an int branch can skip the index lookup.
    private def dispatch(schema: Schema, leftSchema: Schema, rightSchema: Schema, leftIndex: Int, rightIndex: Int,
                         leftDecode: Any => A, rightDecode: Any => B): Any => Either[A, B] = {
      val leftP = leftGuard.guard(if (exactOnly(leftDecoder, leftGuard, rightDecoder, rightSchema)) rightSchema else leftSchema)
      val rightP = rightGuard.guard(if (exactOnly(rightDecoder, rightGuard, leftDecoder, leftSchema)) leftSchema else rightSchema)
      val resolve = useAvro(leftSchema, rightSchema)
      // Hand-built records often supply an Int for a Long. Avoid throwing
      // UnresolvedUnionException per datum when there is no int branch.
      val noIntBranch = resolve && schema.isUnion && schema.getIndexNamed("int") == null
      // When no single branch was resolved, retain the 5.x preference for
      // widening an int to long over floating-point conversion.
      val preferLong = native && leftDecoder.unionDecoding == Encoder.UnionType.Long &&
        (rightDecoder.unionDecoding == Encoder.UnionType.Double ||
          rightDecoder.unionDecoding == Encoder.UnionType.Float)

      { value =>
        // Hand-built records can contain Scala values, raw byte arrays or
        // legacy Java enums unknown to GenericData. Keep the guards for them.
        val index =
          if (!resolve || (noIntBranch && value.isInstanceOf[Int])) -1
          else if (!schema.isUnion) 0
          else try GenericData.get().resolveUnion(schema, value)
          catch { case _: AvroRuntimeException => -1 }
        if (index >= 0 && index == leftIndex) Left(leftDecode(value))
        else if (index >= 0 && index == rightIndex) Right(rightDecode(value))
        else if (resolve && leftIndex < 0 && rightIndex >= 0 && rightP.isDefinedAt(value)) Right(rightDecode(value))
        else if (leftP.isDefinedAt(value)) {
          if (!(preferLong && value.isInstanceOf[Int]) && leftGuard.yieldsTo(value, leftSchema, rightSchema) &&
              rightP.isDefinedAt(value)) Right(rightDecode(value))
          else Left(leftDecode(value))
        } else if (rightP.isDefinedAt(value)) {
          Right(rightDecode(value))
        } else {
          val nameA = leftSchema.getFullName
          val nameB = rightSchema.getFullName
          throw new Avro4sDecodingException(s"Could not decode $value into Either[$nameA, $nameB]", value)
        }
      }
    }
  }
