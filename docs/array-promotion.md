# Schema evolution in arrays and maps with Avro 1.12.2

An `EOFException` saying `Collection claims ...` or `Map claims ...` can occur
on valid data after a schema change. avro4s 5.3.0 switched to Avro 1.12.2
from the 1.11.5 used by avro4s 5.2.0 and 5.2.1. The check in 1.12.2 estimates
how many bytes are needed using the **reader** schema. The writer may have
encoded the same number of items in fewer bytes.

Both fast and classic readers can reject arrays, including a Scala `List`,
`Seq`, `Set`, `Vector` or `Array` encoded as an Avro array. Only the classic
reader has this problem with map values. These schema changes can trigger it.

- Adding a field with a default to an item record, even `note: Option[String] = None`
- Promoting `int` or `long` to `float` or `double`, or `float` to `double`
- Reading `null` as a nullable union, whose tag was absent in the original data

The check needs a known remaining length, as with binary input from a byte
array, `ByteArrayInputStream` or Avro's `ByteBufferInputStream`, and inside
a data-file block. It fails only if the estimated minimum exceeds the bytes
left. Two identical lists in one block can have different outcomes. The
first passes because the second list's bytes are still available. The last
can fail near the block boundary. JSON is unaffected.

Check the actual writer schema and rule out truncation. Hiding the input
length or ignoring an exception would weaken protection against malformed
input. Use the appropriate writer-schema path below for affected data.

## Adding a field to a record

Suppose an array contains records with just an `id`. With the missing-field
support added after avro4s 5.3.0, decode into the **new** Scala type using the
**original** schema. For binary input, `writerSchema` is the schema of the
whole array. A data file carries it in the header.

```scala
import com.sksamuel.avro4s.*
import scala.util.Using

case class Item(id: Int, note: Option[String] = None)

val items = Using.resource(
  AvroInputStream.binary[List[Item]].from(binaryBytes).build(writerSchema, writerSchema)
)(_.iterator.toList)

val itemsFromFile = Using.resource(
  AvroInputStream.data[List[Item]].from(fileBytes).build
)(_.iterator.toList)
```

avro4s matches record fields by name or `@AvroAlias` and uses Scala defaults
for missing fields. Each old item gets `note = None`. This path skips Avro
reader-schema resolution, including enum defaults. If other changes require
that resolution, decode the original model and migrate those changes explicitly.
For an `array<null>` writer, the current `Option` decoder can also read
`List[Option[String]]` with one `None` per element using the writer schema.

For a map of records, use `Map[String, Item]` in both examples and supply
the original **map** schema for binary input. Each key and written `id`
is preserved. A new field such as `weight: Double = 0.25` receives its Scala
default for every value. This also works with the classic reader.

**On avro4s 5.3.0**, the record decoder requires `note` in the schema and the
`Option` decoder requires a union. Read the old model and convert each list
in Scala. The same conversion works for data files with `.build`.

```scala
case class ItemV1(id: Int)

val converted = Using.resource(
  AvroInputStream.binary[List[ItemV1]].from(binaryBytes).build(writerSchema, writerSchema)
)(_.iterator.map(_.map(old => Item(old.id))).toList)
```

## Promoting numbers

In the next 5.x release, the built-in decoders can widen numbers directly
when you supply the original writer schema on both sides. For example,
`AvroInputStream.binary[List[Double]].from(binaryBytes).build(writerSchema, writerSchema)`
accepts an array of ints, longs or floats. This bypasses Avro's reader-schema
resolution. Keep the original schema for each version.

On 5.4.0 and earlier, read the original numeric type and widen after decoding.
Decoding directly to the new type on those versions can cause a failed
conversion to silently take a Scala field default. This example converts an
`array<int>` to a list of doubles.

```scala
import com.sksamuel.avro4s.*
import scala.util.Using

val widened = Using.resource(
  AvroInputStream.binary[List[Int]].from(binaryBytes).build(writerSchema, writerSchema)
)(_.iterator.map(_.map(_.toDouble)).toList)

val fromFile = Using.resource(
  AvroInputStream.data[List[Int]].from(fileBytes).build
)(_.iterator.map(_.map(_.toDouble)).toList)
```

For `Map[String, Int]`, convert each decoded map with
`values.map((key, value) => key -> value.toDouble)`. Use `Long` or `Float`
for those writer types and `toFloat` or `toDouble` for the target type.
As with Avro promotion, large integers can lose precision. Keep custom
decoders on the writer model. Timestamps and decimals need their own
[logical type handling](logical-types.md).

## When to retire these workarounds

Track [AVRO-4361](https://issues.apache.org/jira/browse/AVRO-4361) and the
[proposed Avro fix](https://github.com/apache/avro/pull/4047). A general
solution belongs in Avro's resolver, which can account for nested records,
unions and defaults. avro4s keeps the existing bounds checks and API.

When upgrading Avro, rerun the [collection probes](../avro4s-core/src/test/scala/com/sksamuel/avro4s/codecs/CollectionEvolutionTest.scala)
and [numeric probes](../avro4s-core/src/test/scala/com/sksamuel/avro4s/codecs/NumericArrayPromotionTest.scala).
Once a fixed release resolves the fixtures in both reader modes, replace
the expected failures with successful reads, verify truncated input still
fails and retire the workarounds and README warning.

```sh
nix develop .#java21 --command sbt -batch 'avro4s-core/testOnly *CollectionEvolution* *NumericArrayPromotion*'
```
