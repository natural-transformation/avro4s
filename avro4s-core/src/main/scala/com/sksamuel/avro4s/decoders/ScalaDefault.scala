package com.sksamuel.avro4s.decoders

import magnolia1.{CallByNeed, CaseClass}

import scala.util.control.NonFatal

/** The Scala default of a case class parameter. */
private[decoders] object ScalaDefault {

  /**
    * A function that runs the default of `param` and returns its value. It runs the default each
    * time, and returns None if there is none.
    *
    * Magnolia only offers `evaluateDefault`, which also runs the default to find out whether there
    * is one, and drops that value. That loses a value of a default that counts, or that works only
    * once. So this takes the function below it from a private field. If a later Magnolia has no such
    * field, `evaluateDefault` is used, and the default runs once more per decoder. A parameter that
    * was made for an older Magnolia has neither. Its default has one value for all records.
    */
  def evaluator(param: CaseClass.Param[?, ?]): () => Option[Any] =
    privateEvaluator(param).getOrElse {
      param.evaluateDefault match {
        case Some(default) => () => Some(default())
        case None => () => param.default
      }
    }

  private def privateEvaluator(param: CaseClass.Param[?, ?]): Option[() => Option[Any]] =
    try
      param.getClass.getDeclaredFields
        .find(field => field.getType == classOf[CallByNeed[?]] && field.getName.startsWith("defaultVal"))
        .flatMap { field =>
          field.setAccessible(true)
          field.get(param).asInstanceOf[CallByNeed[Option[Any]]].valueEvaluator
        }
    catch { case NonFatal(_) => None }
}
