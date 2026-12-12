package benchmarks.performance

import com.sksamuel.avro4s.DirectWriter
import org.apache.avro.io.Encoder
import scala.quoted.*

/** Experiment only. This writer assumes the fixture's exact field order and
  * primitive schemas. It deliberately has no public derivation entry point.
  */
private[performance] object PrimitiveWriter {
  inline def derived[T]: DirectWriter[T] = ${generate[T]}

  private def generate[T: Type](using Quotes): Expr[DirectWriter[T]] = {
    import quotes.reflect.*
    val fields = TypeRepr.of[T].typeSymbol.caseFields
    if (fields.isEmpty) report.errorAndAbort("Expected a non-empty case class")

    def body(value: Expr[T], out: Expr[Encoder]): Expr[Unit] = {
      val writes = fields.map { field =>
        val term = Select(value.asTerm, field)
        term.tpe.widen.asType match {
          case '[Int] => '{ $out.writeInt(${term.asExprOf[Int]}) }
          case '[Long] => '{ $out.writeLong(${term.asExprOf[Long]}) }
          case '[Double] => '{ $out.writeDouble(${term.asExprOf[Double]}) }
          case '[Boolean] => '{ $out.writeBoolean(${term.asExprOf[Boolean]}) }
          case _ => report.errorAndAbort("Unsupported fixture field " + field.name)
        }
      }
      Expr.block(writes, '{ () })
    }

    '{ new DirectWriter[T] {
      def write(value: T, out: Encoder): Unit = ${body('value, 'out)}
    } }
  }
}
