# avro4s 5.4.0 release notes

Version 5.4.0 brings direct binary codecs to Scala 3 applications using
Java 21 or later. Before upgrading, review the [upgrade checks](#upgrade-checks)
and the [known issue with schema evolution in arrays and maps](#known-issue-with-schema-evolution-in-arrays-and-maps).
The [release audit](FOLLOW_UPS.md#release-audit-after-44) lists the fixes and
their regression tests.

## Changes since 5.3.0

Binary streams, data files and the Kafka serde can read and write Scala
values directly. Existing callers get the optimization automatically.
Custom codecs can opt in with `Encoder.directWriter`, `Decoder.directReader`,
`DirectWriter`, `DirectReader` and `DirectDecodingFailure`. See the
[performance notes](../benchmarks/PERFORMANCE.md) for fallbacks, benchmarks
and known cases that allocate more.

Direct binary streams now format UUIDs in the stream buffer, avoiding a
temporary byte array per UUID. The canonical 36-character representation
and Avro string limits are unchanged. See the [UUID measurements](codec-experiments.md#write-uuids-into-the-stream-buffer).

The [candidate benchmarks](../benchmarks/results/candidate-5.4.0/README.md)
compare ten binary, Kafka and data-file operations at `5298616c` with 5.3.0.
These measurements predate the release audit. In both run orders, that
revision allocated 94% less memory to serialize an
example `Order` in Kafka and 92% less to deserialize it. The earlier
[full comparison](../benchmarks/results/merged-2026-12/README.md) isolates
the direct codecs from #25 using a baseline that already includes the
reader-cache fix from #26.

Input streams release schemas previously retained by Avro's fast reader.
This includes nested record defaults and custom decoder fallbacks. Classic
reads of recursive schemas now use a reader-owned resolver.
Data files support `buildWithReaderSchema`. Fields absent from an older
record can use a Scala default, `None` or an old name supplied by `@AvroAlias`.

Binary and data-file readers can now read [ordered projections](direct-projection.md)
of unchanged built-in scalar fields directly. Other projections continue
to use Avro resolution.

### Compatibility and migration

- **Temporal values.** Regenerate reader schemas for `Instant` defaults in
  microseconds or nanoseconds. Older defaults could contain milliseconds.
  Out-of-range epoch days now fail on write. With `time-millis`, a generic
  record contains a boxed int for a `LocalTime`. Check any casts and see
  the [logical types guide](logical-types.md).
- **Custom map ordering.** Distinct keys can encode to the same text. New
  writers count the entries actually emitted. If an old map overstated its
  length, regenerate affected messages from the original values.
- **JSON stream compatibility.** The two-field pattern and `copy` method
  from 5.3.0 remain available. A copy retains an explicit reader schema.
  An inferred reader follows the writer. See [stream codecs](stream-codecs.md).
- **Prepared enums.** Rebuild saved functions on upgrade. Within 5.4.0,
  [prepared enum codecs](enum-safety.md#java-serialization) rebuild their
  lookup tables from the codec and schema after Java deserialization.
- **Numeric schema equality.** Derived schemas with small `Long` or `Float`
  defaults now compare equal to their parsed JSON. This also applies to
  [nested defaults](composite-defaults.md). The encoded data is unchanged.
- **Optional numbers.** The default encoders for `Option[Byte]` and
  `Option[Short]` now write present values using the Avro `int` branch.
  The schema and the bytes for `None` are unchanged. The 5.3.0 reader
  accepts the new bytes for both ends of each signed range. If you inspect
  generic records from `Encoder.encode` or `RecordFormat.to`, expect
  `java.lang.Integer` for these present optional values. Scalar fields
  still use boxed bytes and shorts. A `Byte` or `Short` alternative of an
  `Either` now uses an `Integer` too, including inside an outer `Option`.
- **Transient fields.** A bare `@AvroTransient` supplies `None`. When a
  field cannot accept it, or a requested Scala default is missing, both
  decoding modes now report the field. This prevents an enclosing default
  from hiding a written record. Recompile derived decoders to check the
  declared Scala field type. For required fields, declare a Scala default
  and use `@AvroTransient(useDefault = true)`. See the
  [transient field guide](strict-decoding.md#transient-fields).
- **Upgrade warning for [composite defaults](composite-defaults.md#upgrading-from-530).**
  Six default patterns accepted by 5.3.0 can now fail at startup, even when
  writers always supply the field. Check renamed record defaults with
  and without `Option`, nested `None` behind an array or enum, and `Right`
  defaults behind an enum or another record. Those defaults failed or
  returned the wrong value for missing fields. When every writer supplies
  the field, `@AvroNoDefault` on the outer field preserves the 5.3.0 wire
  bytes in all six cases. Otherwise choose a compatible reader default.
  Derivation now converts narrow integers, dates, nested collections,
  records and `Either` defaults recursively. `Option[Either[A, B]]` keeps
  its null, left and right indices.
- **Enums.** Derived 5.x codecs retain positional mapping. Use
  `EnumCodec(EnumMapping.ByName)` for name-based resolution. A reordered
  schema may already contain the wrong symbols. Check the original writer
  and follow [Old enum data](../README.md#old-enum-data) before converting.
  Writing a Scala enum case with per-value fields now fails. Use a union of
  records to preserve the payload. Renamed Scala enum defaults use their
  derived symbols. See [enum compatibility](enum-safety.md).
- **JSON.** JSON streams now honor the reader schema. To reproduce a historical
  interpretation, pass the old schema as both schemas. JSON iteration reports
  malformed input and stops when the next record boundary is unknown.
- **Data files.** Writers honor scalar encoders. When a damaged record makes
  the next record boundary unknown, the reader reports the error and resumes
  at the next block. If records were skipped, it first reports their count in
  one `SkippedDataFileRecordsException`. Framing errors end iteration. Detecting
  a partial block count requires access to Avro's buffered framing state.
  See [data-file recovery](data-file-recovery.md).
- **Tuples and `Either`.** Older `Tuple6` schemas used the fifth element's
  type for the sixth field. Supply the historical writer schema when reading
  that data. `Tuple2` through `Tuple5` encoders now match fields by name.
  Check data written with reordered decimal fields for lost precision.
  `Either` supports a derived record union on the right and legacy Avro Java
  enums. Exact numeric branches take precedence over widening. Logical
  values and byte lists keep their side and their written payload.
  See [tuple and union compatibility](tuples-and-either.md).
- **Buffers.** Keep binary input arrays and shared buffers unchanged until
  reading finishes. A truncated number can now raise a different exception
  and end iteration earlier. Decoders may run on leading fields before later
  corruption is detected. Error ordering or Avro's field context can differ.
- **Kafka.** A serde captures its schema at construction. Sequential messages
  reuse prepared codecs and overlapping calls prepare independently. Rebuild
  Java-serialized codec instances when upgrading. Serde streams close on failure.
- **Cats.** Non-empty collection encoders and decoders honor the supplied
  array's item schema, including namespace overrides.
- **Maps.** Custom value decoders run in Avro's iteration order, after
  duplicate keys are resolved. Invalid UTF-8 keys remain ambiguous.
- **Memory.** Open streams can retain buffers sized for the largest value.
  Separate streams per message can allocate more when writing several medium
  strings or omitting many list fields while reading.

### Upgrade checks

- **Mapped fields.** `SchemaFor.withFieldMapper` now records the original
  Avro name on renamed fields in the `avro4s.originalName` property. This
  lets derived record codecs match values and nested defaults, including
  after a schema JSON round trip. The property changes schema JSON and can
  require a registry update. It preserves field order, binary layout and
  parsing fingerprints. Keep the historical writer schema and supply the
  new mapped reader schema for older data without the property. For an
  external schema with no mapping information, use explicit `@AvroName`
  annotations. Review records re-encoded by an older reader for values
  that may have been replaced by Scala defaults.
- **Decimal defaults can break schema derivation on upgrade.** A default
  that exceeds the precision after rounding now raises `AvroTypeException`
  with the record and field names, even on a write-only path. At the default
  scale and precision, `999999.995` rounds to `1000000.00` and fails.
  Correct the default, review compatibility before increasing `ScalePrecision`,
  or use `@AvroNoDefault` if old records never need this default.
  Regenerate affected reader schemas and keep the original writer schemas
  for existing data. Optional decimals retain the binary union tags used
  in 5.3.0, including in the default Kafka serde. Stored decimal values
  need no rewrite. See the [decimal migration guide](decimal-defaults.md).
- **Check timestamp ranges and reader schemas before upgrading.** The default
  `LocalDateTime` range runs from `1677-09-21T00:12:43.145224192` through
  `2262-04-11T23:47:16.854775807`. Writes outside it now throw
  `ArithmeticException`. Check sentinel dates such as year 9999. Previous
  versions silently wrapped them, and the original date cannot be recovered
  from the stored value alone.
  A custom `SchemaFor[LocalDateTime]` with `timestamp-micros` covers roughly
  292,000 years either side of the epoch and drops sub-microsecond precision.
  This changes the meaning of the encoded numbers. Data files carry their
  writer schema. Coordinate raw binary and Kafka producers and consumers
  before switching units, and keep old messages identifiable.
  Binary, data-file and JSON readers now reject incompatible
  timestamp and time units, decimal scales and decimal text/bytes conversions
  when a stream is built. Errors identify the original writer field.
  Data files can supply the schema for `LocalDateTime` and `LocalTime` directly
  from the header. See the [logical types migration guide](logical-types.md).
- **[Strict decoding](strict-decoding.md) is opt-in.** `Decoder[T].strict`
  rejects invalid present values, including an explicit null for `Byte`
  or `Boolean`. Lazy fields keep their decoding policy when
  the writer schema changes. Shared record converters and Kafka decoders
  prepare separate functions if used under both policies. Missing fields
  still get defaults. Transient defaults are evaluated per record where
  Magnolia exposes the evaluator.
- **Call `flip()` after filling a `ByteBuffer` with `put`.** Binary, JSON and
  data-file streams using `.from(buffer)` now read from the current position
  up to the limit, including for heap buffers and slices. A full, unflipped
  buffer gives an empty binary stream without an error. Direct and read-only
  buffers keep their positions too. A buffer created with
  `ByteBuffer.wrap(bytes, offset, length)` already selects the intended range.
  See [stream codec compatibility](stream-codecs.md).
- **FIXED strings.** [Removing zero padding](decoder-compatibility.md) is
  opt-in because a genuine trailing NUL cannot be distinguished from padding.

## Known issue with schema evolution in arrays and maps

avro4s 5.3.0 and 5.4.0 both use Apache Avro 1.12.2.
[AVRO-4361](https://issues.apache.org/jira/browse/AVRO-4361) can cause an
`EOFException` on valid binary input or near the end of a data-file block.
Adding a field with a default, even `note: Option[String] = None`, to records
inside a `List` can trigger it. Both readers can reject arrays. Only the
classic reader has this issue with maps.

- **Added fields.** In 5.4.0, decode the new case class with the
  original writer schema. Use `build(writerSchema, writerSchema)` for binary
  input or `build` for data files. This uses Scala defaults and skips Avro
  reader-schema resolution. On 5.3.0, read the old class and convert it in Scala.
- **Floating-point promotions.** Read the original numeric type and widen
  the decoded values explicitly with `toFloat` or `toDouble`.

See the [array and map migration examples](array-promotion.md).
