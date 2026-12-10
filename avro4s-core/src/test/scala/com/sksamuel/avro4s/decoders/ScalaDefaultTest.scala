package com.sksamuel.avro4s.decoders

import com.sksamuel.avro4s.Decoder
import magnolia1.CaseClass
import org.apache.avro.SchemaBuilder
import org.apache.avro.generic.GenericData
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

object ScalaDefaultTest {

  /** A parameter without the private field that Magnolia's own parameters have. */
  final class OtherParam(value: Option[() => Any])
    extends CaseClass.Param[Decoder, Any]("x", 0, false, IArray.empty[Any], IArray.empty[Any]) {
    type PType = Any
    override def typeclass: Decoder[Any] = null
    override def deref(value: Any): Any = null
    override def default: Option[Any] = value.map(_())
    override def evaluateDefault: Option[() => Any] = value
  }

  /** A parameter that only has a value for its default, as older versions of Magnolia make it. */
  final class ValueParam(label: String, value: Option[Any], decoder: Decoder[Any])
    extends CaseClass.Param[Decoder, Any](label, 0, false, IArray.empty[Any], IArray.empty[Any]) {
    type PType = Any
    override def typeclass: Decoder[Any] = decoder
    override def deref(value: Any): Any = null
    override def default: Option[Any] = value
  }
}

/** The default of a parameter when Magnolia's private evaluator cannot be found. */
class ScalaDefaultTest extends AnyFunSuite with Matchers {
  import ScalaDefaultTest.*

  test("a default is run each time") {
    var calls = 0
    val default = ScalaDefault.evaluator(new OtherParam(Some { () => calls += 1; calls }))
    List(default(), default()) shouldBe List(Some(1), Some(2))
  }

  test("a parameter without a default gives nothing") {
    ScalaDefault.evaluator(new OtherParam(None))() shouldBe None
    ScalaDefault.evaluator(new ValueParam("x", None, null))() shouldBe None
  }

  test("a parameter that only has the value of its default") {
    ScalaDefault.evaluator(new ValueParam("x", Some(42), null))() shouldBe Some(42)
    val prepared = SchemaBuilder.record("Written").fields().requiredInt("x").endRecord()
    val other = SchemaBuilder.record("Other").fields().requiredInt("y").endRecord()
    val param = new ValueParam("x", Some(42), Decoder[Int].asInstanceOf[Decoder[Any]])
    new SchemaFieldDecoder[Any](param, prepared).decode(new GenericData.Record(other)) shouldBe 42
  }
}
