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

A two-branch `Either` still binds Left to the first supplied schema and
Right to the second by default. If another producer orders records as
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
* Cats `Validated` uses each wrapper's `value` schema. Check historical
  messages if producers used custom decimal scales or swapped the wrapper
  order. Verify both the side and the amount against an independent source.
* Reading with the writer schema supports widening Avro ints and longs to
  `Float` or `Double`, and floats to `Double`. Check fields previously
  replaced by Scala defaults. Ordinary floating-point rounding still applies.
* To fail on incompatible codecs and retain defaults for individual bad
  values, use `Decoder[T].withPolicy(DecodingPolicy.RejectConfigurationErrors)`.
  Use [strict decoding](strict-decoding.md) to reject both. The default 5.x
  policy can silently substitute an enclosing default for a failed field.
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
given SchemaFor[Age] = SchemaFor[Short].forType[Age]
```

A same-type `SchemaFor.map` preserves the original conversion hooks. When
changing the Scala type, `map` and `forType` can use its encoder for defaults.
Use `.withEncoderDefaults` to request that conversion on an existing field
schema. A custom default converter still takes priority.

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
