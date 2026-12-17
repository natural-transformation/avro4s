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
  A raw string field now rejects a decimal branch even in a union that
  also contains text. For example, 5.4.0 could read the decimal `0.0065`
  as `"A"`. Use `Either[String, BigDecimal]` to keep both representations.
  With `BigDecimals.AsString`, a `BigDecimal` reader still uses the writer's
  scale on a decimal branch. For example, the bytes `0x31 0x31` at scale 2
  mean `125.93`, while the string `"11"` means `11`.
  When one decimal field accepts text, bytes or several fixed types, keep
  the full Avro name on each fixed value so the reader can find its scale.
  For a union of `time-millis` and `time-micros`, preserve the raw `Int` and
  `Long` values. Widening both to `Long` loses the distinction between units.
* In mixed raw unions, a plain value uses the reader's conversion. In
  `[int, timestamp-micros]`, the default `Instant` reader interprets `7` as
  seven milliseconds and `7L` as seven microseconds. A custom money decoder
  can still read a plain long as cents beside text and decimal bytes.
  The full name of a fixed value must appear in the writer union. If that
  branch has no scale, a fixed decimal reader uses its own scale, even if
  its type has a different name. A neighboring decimal never supplies it.
  Check historical data for incompatible units or unmatched fixed types
  with `.strict` to prevent Scala defaults from hiding failed conversions.
* A registry schema used with `FromRecord` can allow null for a required
  Scala field. If the reader says `[null, timestamp-millis]` and the writer
  says `timestamp-micros`, a present `1000000L` still means one second.
  The same rule applies to decimal scales and collection elements. Use
  `Option` when an actual null is a valid value in your application.
* Cats `Validated` uses each wrapper's `value` schema for units and preserves
  the derived enum symbols and `Either` sides. Use the generated
  `InvalidWrapper` and `ValidWrapper` name prefixes. Earlier versions could
  write arbitrary names such as `Failure` and `Success` but could not read
  them. These layouts now fail preparation. Check historical
  messages if producers used custom decimal scales or swapped the wrapper
  order. Verify both the side and the amount against an independent source.
* In a `Validated` payload, two Scala parameters can read the same old field
  through `@AvroAlias`. On write, **every field in the supplied record needs
  one source**. A parameter supplies its current name first. If the schema
  contains both the current name and the alias, the old field needs its own
  parameter. When two parameters share an alias, project to a record with
  one source for that field before writing.
* A required `Validated` payload can use a matching branch in a larger
  union. A decimal uses the same branch as a present `Option[BigDecimal]`.
  A present `Some(x)` can supply a required field, but `None` needs a null
  branch. For `Either` and sealed traits, supply the whole union. Writing
  just one case as a record could previously label a different case with
  that record's name. Check all cases for extra fields when upgrading.
  Preparing an encoder for an unused case can also fail.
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
* For `Either[Long, X]` with a hand-written timestamp decoder for `X`,
  the second branch of `[int, timestamp-millis]` now goes to that decoder.
  Version 5.4.0 could return the raw milliseconds as a `Left`. Check both
  branches against historical messages before switching readers. If your
  producer used that timestamp branch for plain numbers, keep an explicit
  decoder for those messages until you can rewrite them.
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

**Check the binary tags of mapped enums.** With a same-type transformation
such as `SchemaFor.derived[Color].map[Color](identity)`, 5.4.0 could derive
`[null, Color]` for `color: Option[Color] = Some(Color.Green)`. Version 5.3.0
and the corrected schema both put `Color` first. A Kafka topic spanning
these versions can contain both orders. Reading 5.4.0 bytes with the new
schema alone can turn a present color into `None` or fail. For
[Kafka and raw binary](#kafka-and-raw-binary), identify the writer version
for each message and keep both schemas until old data has been consumed
or rewritten.

Changing the Scala type with `map` or `forType` keeps schema construction
independent of encoder lookup. Add `.withEncoderDefaults` to use the wrapper
encoder for defaults, as above. Supply one unambiguous encoder at that point.
A custom default converter takes priority. Serialization preserves the
finished schema. Reapply the encoder before deriving new enclosing defaults.

For a transparent wrapper extend `Encoder.Delegating(base)` or
`Decoder.Delegating(base)` and call the corresponding superclass method.
This preserves missing-field behavior and scalar union selection. For
example, a decorated `Decoder[Option[Instant]]` prepared with
`[null, timestamp-millis]` reads
the int and long in `[null, int, timestamp-micros]` as milliseconds and
microseconds respectively. An explicit null still gives `None`.

When reading raw records, `Decoder.Delegating` around a whole list or map
uses one schema for all elements. For `[int, timestamp-micros]` elements,
it can read the int `7` as seven microseconds instead of seven milliseconds.
To preserve each element's unit, apply your transformation with `.map` on
the built-in collection decoder, or decorate the `Instant` decoder before
deriving the collection decoder.

Narrow integer encoders composed with `contramap` now write integers in
options and unions.
`Encoder.shortAsInt` and `Encoder.byteAsInt` also return boxed integers for
scalar int schemas. The default scalar boxes remain unchanged.

Parsing canonical form strips `avro4s.originalName` and logical annotations.
If a writer's mapped field names survive but the mapping property is gone,
prepare the reader with `SchemaFor[T].withFieldMapper(SnakeCase).schema`
or supply explicit `@AvroName` annotations. Preserve the full writer schema
for units and defaults. Missing metadata cannot be inferred from values.
For `Validated[E, T]`, the mapper on the implicit `SchemaFor[T]` also applies
when the file header has only the mapped field names.

To preserve fields of Scala enum cases, opt into [record unions](enum-safety.md)
with `@AvroUnion`. Rebuild serialized functions on upgrade. Within this
version, prepared decimal and enum codecs reconstruct their Avro state on
deserialization. See also [data-file recovery](data-file-recovery.md) for
assemblies without an Avro version in the manifest.
