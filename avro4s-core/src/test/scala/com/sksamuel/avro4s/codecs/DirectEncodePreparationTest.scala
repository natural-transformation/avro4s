package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.encoders.DirectPreparation
import com.sksamuel.avro4s.typeutils.{Annotations, EnumOrdering, Names, SubtypeOrdering}
import com.sksamuel.avro4s.{AvroName, AvroNamespace, AvroSortPriority, Encoder}
import magnolia1.{AutoDerivation, CaseClass, SealedTrait}
import org.apache.avro.{Schema, SchemaBuilder}
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object DirectEncodePreparationTest {

  sealed trait Plain
  case object Zebra extends Plain
  case object Apple extends Plain
  case object Mango extends Plain

  sealed trait Annotated
  case object Last extends Annotated
  @AvroSortPriority(2) case object Second extends Annotated
  @AvroName("aaa") case object Renamed extends Annotated
  @AvroSortPriority(3) case object First extends Annotated
  @AvroNamespace("a.b") case object Moved extends Annotated
  @AvroSortPriority(2) case object AlsoSecond extends Annotated
  @AvroSortPriority(-1) case object VeryLast extends Annotated

  /** Gives access to the description of a sealed trait that Magnolia passes to the encoders. */
  final class Description[T](val subtypes: Option[SealedTrait[Description, T]])

  object Description extends AutoDerivation[Description] {
    def join[T](ctx: CaseClass[Description, T]): Description[T] = new Description(None)
    def split[T](ctx: SealedTrait[Description, T]): Description[T] = new Description(Some(ctx))
  }

  val plain: SealedTrait[Description, Plain] = Description.derived[Plain].subtypes.get
  val annotated: SealedTrait[Description, Annotated] = Description.derived[Annotated].subtypes.get
}

/** The cheaper preparation steps of the direct writers give the result of the generic steps. */
class DirectEncodePreparationTest extends AnyFunSuite with Matchers {

  import DirectEncodePreparationTest.*

  private def checkUnionOrder[T](ctx: SealedTrait[Description, T]): Unit = {
    val order = DirectPreparation.unionOrder(ctx)
    order.positions.toSeq.map(ctx.subtypes(_)) shouldBe ctx.subtypes.sorted(SubtypeOrdering).toSeq
    order.fullNames.toSeq shouldBe ctx.subtypes.toSeq.map(st => new Names(st.typeInfo, Annotations(st.annotations)).fullName)
  }

  private def checkEnumOrder[T](ctx: SealedTrait[Description, T]): Unit =
    DirectPreparation.enumOrder(ctx).toSeq.map(ctx.subtypes(_)) shouldBe ctx.subtypes.sortBy(_.index).sorted(EnumOrdering).toSeq

  test("the subtypes of a union are in the order of SubtypeOrdering") {
    checkUnionOrder(plain)
    checkUnionOrder(annotated)
  }

  test("the subtypes of an enum are in the order of EnumOrdering") {
    checkEnumOrder(plain)
    checkEnumOrder(annotated)
  }

  test("the element schema of an option is the one its encoder is prepared with") {
    // An element encoder that only records the schema it is prepared with.
    var seen: Option[Schema] = None
    val recording: Encoder[String] = new Encoder[String] {
      def encode(schema: Schema): String => AnyRef = {
        seen = Some(schema)
        value => value
      }
    }
    def generic(schema: Schema): Either[String, Schema] =
      outcome { Encoder.given_Encoder_Option[String](using recording).encode(schema); seen.get }
    val union = SchemaBuilder.unionOf
    val schemas = Seq(
      union.nullType.and.stringType.endUnion,
      union.stringType.and.nullType.endUnion,
      union.nullType.and.stringType.and.intType.endUnion,
      union.stringType.and.nullType.and.intType.endUnion,
      union.stringType.and.intType.and.nullType.endUnion,
      // Schemas that an option rejects.
      union.stringType.and.intType.endUnion,
      union.nullType.endUnion,
      Schema.createUnion(),
      SchemaBuilder.builder.stringType,
      SchemaBuilder.builder.nullType)
    schemas.foreach { schema =>
      withClue(s"$schema: ") { outcome(DirectPreparation.optionElementSchema(schema)) shouldBe generic(schema) }
    }
  }

  private def outcome(schema: => Schema): Either[String, Schema] =
    try Right(schema) catch { case e: Exception => Left(e.toString) }
}
