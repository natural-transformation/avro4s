# Numeric array promotion with Avro 1.12.2

Avro 1.12.2 can reject valid short numeric arrays when resolving an `int` or
`long` writer to a `float` or `double` reader, or a `float` writer to `double`.
Its collection bounds check uses the reader's minimum element width rather than
the encoded writer width. Both fast and classic readers are affected when the
remaining input length is known, including byte-array binary streams and data
file blocks. Disabling the fast reader is not a workaround.

The durable probe is
[`NumericArrayPromotionTest.scala`](../avro4s-core/src/test/scala/com/sksamuel/avro4s/codecs/NumericArrayPromotionTest.scala).
It pins the valid binary fixture `[6, 2, 4, 6, 0]`, representing the array
`[1, 2, 3]`, and covers all five affected promotions in both formats and both
reader modes. An upstream fix should make this probe fail; then remove the
expected-failure assertion and verify ordinary schema resolution before retiring
this compatibility recipe.

## Explicit compatibility path

Read the original writer model with its writer schema, then widen the decoded
Scala values. This uses the normal decoder and retains Avro's bounds checks;
it does not disguise the input length, catch decoding failures, or bypass
logical-type conversions.

```scala
import com.sksamuel.avro4s.*
import scala.util.Using

// writerSchema is the actual array<int> schema used to write binaryBytes.
val widened = Using.resource(
  AvroInputStream.binary[List[Int]].from(binaryBytes).build(writerSchema, writerSchema)
)(_.iterator.map(_.map(_.toDouble)).toList)

// A data file carries its own writer schema. Do not supply the promoted schema.
val fromFile = Using.resource(
  AvroInputStream.data[List[Int]].from(fileBytes).build
)(_.iterator.map(_.map(_.toDouble)).toList)
```

Use `List[Long]` for an `array<long>` writer and `List[Float]` for an
`array<float>` writer; apply `toFloat` or `toDouble` only after decoding. For a
record containing arrays, read a case class matching the writer model and map
it to the desired reader model. Aliases, newly added reader defaults, nested
projections and unrelated schema changes are not automatically reproduced by
this recipe: migrate those explicitly in Scala or retain ordinary Avro
resolution where it works. Keep custom decoders and logical-type handling on
the writer model; the example is for plain numeric arrays, not timestamps or
decimals. As with Avro's numeric promotion, integer-to-floating conversion can
lose precision; use a different target if exact large integers are required.

Decision: no new general-purpose compatibility API. A correct automatic fix
needs writer-aware sizing throughout Avro resolution, including nested records,
unions, defaults and conversions. Masking remaining lengths would weaken input
validation. The small, explicit migration keeps existing behavior and makes the
conversion visible to the caller.

Run the probe and recipe regression tests with:

```sh
nix develop --command sbt 'avro4s-core/testOnly com.sksamuel.avro4s.codecs.NumericArrayPromotionTest'
```
