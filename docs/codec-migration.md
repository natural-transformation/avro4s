# Codec migration for the next 5.x release

Review old writer schemas **before deploying a new reader**. Keep the original
messages until you have checked values against the source system. A reader
cannot recover precision that an earlier writer already discarded.

## Kafka and raw binary

The default Kafka `GenericSerde` reads each message with its local schema as
both writer and reader. Raw binary carries no schema identifier. In 5.x,
changing `amount: Option[Int] = None` to `amount: Option[Int] = Some(1)`
can change the union from `[null, int]` to `[int, null]`. Reading the old
bytes for `Message(1, Some(50), 7)` with only the new schema can yield
`Message(1, None, 50)` without an error.

When the writer version is known, supply its schema explicitly. This keeps
the serde's current schema for new writes and for reading resolved records.

```scala
import com.sksamuel.avro4s.*
import com.sksamuel.avro4s.kafka.GenericSerde
import org.apache.avro.Schema

case class Message(id: Int, amount: Option[Int] = Some(1), tail: Int)

def historicalReader(writerSchema: Schema) =
  new GenericSerde[Message]().deserializerFor(writerSchema)
```

Select the reader using a trusted version identifier or separate topics.
Do not try different schemas until one decodes successfully. For raw
binary streams use `build(writerSchema, readerSchema)`. Data files use their
header. Continue to check the [array and map limitations](array-promotion.md)
when resolving two schemas.

For new data, `SchemaFor[Message].withNullFirst.schema` moves null to the
front of each nullable union while retaining the other branches' order.
Apply it to the finished record schema on both ends. It changes existing
null-last tags and cannot repair a default that already fails derivation.
Check whether other consumers support defaults on later union branches.

## Either and existing data

Two record or enum alternatives still bind Left to the first supplied schema
and Right to the second by default. If another producer orders records as
`[Accepted, Rejected]`, the following codec binds them by full Avro name
and writes the indices in the producer's order.

```scala
import com.sksamuel.avro4s.*

case class Rejected(id: Int)
case class Accepted(id: Int)
given Codec[Either[Rejected, Accepted]] = EitherCodec.byName
```

Declare the codec before deriving the enclosing record. The two sides need
distinct single-branch schemas. A missing or ambiguous name fails preparation.
Both the physical type and full name must match. A field-level namespace
override or changing `time-millis` (int) to `time-micros` (long) can break
that match. Two timestamp units on a long still use the same physical branch.
For two enums, choosing the branch and choosing a symbol within the enum
are separate decisions. See [old enum data](../README.md#old-enum-data).

**Historical positional writes need the old mapping.** A 5.x writer using
that reversed schema could put `Right(Accepted(7))` under the name
`Rejected`. A positional reader prepared with that same reversed schema
returns the original Right. A by-name reader returns Left. Use
`build(old, old)` for binary input or `build` with the original file header.
For Kafka, configure the serde itself with the historical schema. Calling
`deserializerFor(old)` on a serde with the opposite reader order resolves
the record by name before Scala decoding. Rewrite verified messages to a
separate version before switching. Strict decoding alone cannot distinguish
the two histories.

## Decimals, time and numeric conversions

* A raw `GenericRecord` with a different schema now supplies the units of
  matching union branches, including in options, arrays and maps. A scale-4
  amount of `12.5000` could previously become `1250.00` inside an `Either`
  prepared at scale 2. Re-read the original records. Streams with explicit
  writer and reader schemas still reject incompatible [units](logical-types.md).
  Decimal bytes and fixed values cannot be interpreted as UTF-8 by a raw
  string field. A decimal value needs a scale from the writer or reader.
  When one decimal field accepts text, bytes or several fixed types, keep
  the full Avro name on each fixed value so the reader can find its scale.
  For a union of `time-millis` and `time-micros`, preserve the raw `Int` and
  `Long` values. Widening both to `Long` loses the distinction between units.
* Cats `Validated` uses each wrapper's `value` schema for units and preserves
  the derived enum symbols and `Either` sides. Use the generated
  `InvalidWrapper` and `ValidWrapper` name prefixes. Earlier versions could
  write arbitrary names such as `Failure` and `Success` but could not read
  them. These layouts now fail preparation. Check historical
  messages if producers used custom decimal scales or swapped the wrapper
  order. Verify both the side and the amount against an independent source.
* In a `Validated` payload, two Scala parameters can read the same old field
  through `@AvroAlias`. For writes, an exact name wins. Otherwise only one
  parameter may supply the old field. If two parameters share its alias,
  project to a record with one source for that field before writing.
  A present `Some(x)` can be written to a required field. Check for `None`
  before using a schema that disallows null.
* Reading with the writer schema supports widening Avro ints and longs to
  `Float` or `Double`, and floats to `Double`. Check fields previously
  replaced by Scala defaults. Ordinary floating-point rounding still applies.
* Built-in scalar alternatives use the same branch assignment on read
  and write when both representations identify the opposite branch. With
  `Either[Double, LocalDate]` and `[date, double]`, a date stays on the right.
  An unannotated int still selects a date ahead of a widening conversion
  to long. When an older int could widen to either a long or a floating-point
  value in a raw record, the 5.x long preference is retained.
* With only a data-file header, an `[int, long]` union read as
  `Either[Long, Double]` widens the two branches in place. A long value
  of 8 on the second branch now gives `Right(8.0)`. Version 5.4.0 could
  return `Left(8L)`. Review code that depends on the side of historical values.
* `Decoder[T].withPolicy(DecodingPolicy.RejectConfigurationErrors)` reports
  configuration exceptions and failed conversions between incompatible
  field types when a raw record and a separate reader schema are available.
  With the file header alone, use [strict decoding](strict-decoding.md) to
  catch all conversion failures. The default 5.x policy can silently
  substitute an enclosing default for a failed field.
* For a historical int schema, `given Encoder[Long] = Encoder.checkedLong`
  rejects values outside the signed 32-bit range. The default 5.x encoder
  can truncate such a value. Prefer an Avro long for new data.

## Defaults and custom codecs

Recompile derived codecs and compare generated defaults with registered
reader schemas. Test records missing each new field. Temporal values,
tuples, renamed enum symbols and Cats non-empty collections now use their
field or element representation. [Ambiguous defaults](composite-defaults.md)
can fail at derivation. Existing explicit converters and the millisecond
`Instant.MIN` and `Instant.MAX` defaults retain their behavior.

```scala
import com.sksamuel.avro4s.*

case class Age(years: Short)
given Encoder[Age] = Encoder[Short].contramap(_.years)
given Decoder[Age] = Decoder[Short].map(Age.apply)
given SchemaFor[Age] = SchemaFor[Short].forType[Age].withEncoderDefaults
```

A same-type `SchemaFor.map` preserves the original conversion hooks. This
can change a previously registered default if an earlier version dropped
your converter. A merged numeric default can also render as `1` where a
registry previously saw `1.0`. Compare the exported JSON before registering it.

Changing the Scala type with `map` or `forType` keeps schema construction
independent of encoder lookup. Add `.withEncoderDefaults` to use the wrapper
encoder for defaults, as above. Supply one unambiguous encoder at that point.
A custom default converter takes priority. Serialization preserves the
finished schema. Reapply the encoder before deriving new enclosing defaults.

For a transparent wrapper extend `Encoder.Delegating(base)` or
`Decoder.Delegating(base)` and call the corresponding superclass method.
This retains union and absent-field behavior. Narrow integer encoders
composed with `contramap` now write integers in options and unions.
`Encoder.shortAsInt` and `Encoder.byteAsInt` also return boxed integers for
scalar int schemas. The default scalar boxes remain unchanged.

Parsing canonical form strips `avro4s.originalName` and logical annotations.
If a writer's mapped field names survive but the mapping property is gone,
prepare the reader with `SchemaFor[T].withFieldMapper(SnakeCase).schema`
or supply explicit `@AvroName` annotations. Preserve the full writer schema
for units and defaults. Missing metadata cannot be inferred from values.

To preserve fields of Scala enum cases, opt into [record unions](enum-safety.md)
with `@AvroUnion`. Rebuild serialized functions on upgrade. Within this
version, prepared decimal and enum codecs reconstruct their Avro state on
deserialization. See also [data-file recovery](data-file-recovery.md) for
assemblies without an Avro version in the manifest.
