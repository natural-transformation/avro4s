# avro4s 5.4.0 release candidate

The first section covers changes already on master after #25 and #26.
The [review checklist](FOLLOW_UPS.md) tracks which additional fixes to include
before publishing. No release tag is implied by these notes.

## Changes since 5.3.0

Binary streams, data files and the Kafka serde can read and write Scala
values directly. Existing callers get the optimization automatically.
Custom codecs can opt in with `Encoder.directWriter`, `Decoder.directReader`,
`DirectWriter`, `DirectReader` and `DirectDecodingFailure`. See the
[performance notes](../benchmarks/PERFORMANCE.md) for fallbacks, benchmarks
and known cases that allocate more.

The [post-merge comparison](https://github.com/natural-transformation/avro4s/pull/41)
measured the direct codecs against the version with the reader-cache fix.
For the example order, Kafka serialization allocated 94% less and
deserialization allocated 92% less. Timings came from a shared workstation.

Input streams release schemas previously retained by Avro's fast reader.
This includes nested record defaults and custom decoder fallbacks.
Data files support `buildWithReaderSchema`. Fields absent from an older
record can use a Scala default, `None` or an old name supplied by `@AvroAlias`.

### Compatibility and migration

- **Enums.** Derived 5.x codecs retain positional mapping. Use
  `EnumCodec(EnumMapping.ByName)` for name-based resolution. A reordered
  schema may already contain the wrong symbols. Check the original writer
  and follow [Old enum data](../README.md#old-enum-data) before converting.
- **JSON.** JSON streams now honor the reader schema. To reproduce a historical
  interpretation, pass the old schema as both schemas. JSON and container
  iterators report damaged input and terminate when the next boundary is unknown.
- **Tuples.** Older Tuple6 schemas used the fifth element's type for the sixth
  field. Supply the actual historical writer schema when reading that data.
- **Buffers.** Keep binary input arrays and shared buffers unchanged until
  reading finishes. A truncated number can now raise a different exception
  and end iteration earlier. Decoders may run on leading fields before later
  corruption is detected. Error ordering or Avro's field context can differ.
- **Kafka.** A serde captures its schema at construction. Sequential messages
  reuse prepared codecs and overlapping calls prepare independently. Rebuild
  Java-serialized codec instances when upgrading.
- **Maps.** Custom value decoders run in Avro's iteration order, after
  duplicate keys are resolved. Invalid UTF-8 keys remain ambiguous.
- **Memory.** Open streams can retain buffers sized for the largest value.
  Separate streams per message can allocate more when writing several medium
  strings or omitting many list fields while reading.

## Additional changes under review

These are proposed changes. Confirm the associated PRs in the checklist
before moving items into the published notes.

- **Decimal defaults can break schema derivation on upgrade.** A default
  that exceeds the precision after rounding now raises `AvroTypeException`
  with the record and field names, even on a write-only path. At the default
  scale and precision, `999999.995` rounds to `1000000.00` and fails.
  Correct the default, review compatibility before increasing `ScalePrecision`,
  or use `@AvroNoDefault` if old records never need this default.
  Regenerate affected reader schemas and keep the original writer schemas
  for existing data. Optional decimals retain the binary union tags used
  in 5.3.0, including in the default Kafka serde. Stored decimal values
  need no rewrite. See the [decimal migration guide](https://github.com/natural-transformation/avro4s/blob/1e7fdb835c6dda75a97a713332157d705406cc7b/docs/decimal-defaults.md).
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
  Binary and data-file readers now join JSON in rejecting incompatible
  timestamp and time units, decimal scales and decimal text/bytes conversions
  when a stream is built. Errors identify the original writer field.
  Data files can supply the schema for `LocalDateTime` and `LocalTime` directly
  from the header. See the [logical types migration guide](https://github.com/natural-transformation/avro4s/blob/709b4f15d4f8b55106c46af66fc1ec69cfb5c0cb/docs/logical-types.md).
- Other defaults now cover narrow integers, dates, nested collections,
  records and `Either`. Decimals inside record defaults need both #27 and #31.
- `Decoder[T].strict` opts into failure on invalid present values, including
  null bytes and booleans. Lazy fields keep their decoding policy when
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
- Fixed-text unpadding is opt-in because a genuine trailing NUL cannot be
  distinguished from padding.
- Data files honor scalar encoders. A bad datum may be followed by one
  `SkippedDataFileRecordsException` reporting skipped records before the next
  block. Framing errors still terminate iteration. Partial-count detection
  requires access to the pinned Avro version's buffered framing state.
- Enums carrying per-value fields fail on write rather than losing their
  payload. Use a union of records for those values. Renamed Scala enum
  defaults use their derived symbols. Tuple encoders match named fields.
  `Either` supports a derived record union on the right and legacy Java enums.
- Cats non-empty collection encoders and decoders honor the supplied array's
  item schema, including namespace overrides. Kafka serde streams close
  on failure. Recursive classic reads use a reader-owned resolver.
- Simple ordered projections and UUID writes avoid additional allocations.
  Complex projections continue to use Avro resolution.
