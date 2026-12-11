package benchmarks.performance

import com.sksamuel.avro4s.*
import org.apache.avro.Schema
import org.openjdk.jmh.annotations.*

/**
  * Export validation alone: `AvroSchema` with an already derived `SchemaFor`.
  * It checks the named definitions of the representative `Order` graph and
  * isolates that cost from derivation.
  */
@State(Scope.Thread)
class SchemaValidationBenchmarks extends CodecBenchmarkParams {
  import DomainFixtures.*

  @Benchmark def validateOrder(): Schema = AvroSchema[Order](using orderSchemaFor)
}
