# Logical units in streams

## Upgrading from 5.3.0

**Check sentinel dates before deploying.** By default, avro4s encodes
`LocalDateTime` as a signed 64-bit `timestamp-nanos` count relative to
the Unix epoch, using UTC. The inclusive limits are
`1677-09-21T00:12:43.145224192` and `2262-04-11T23:47:16.854775807`.
Writing a value outside that interval now throws `ArithmeticException`.

For example, 5.3.0 silently encoded `9999-12-31T00:00` as
`1816-03-29T05:56:08.066277376`. The stored number also represents a
valid date in 1816. Neither version can recover the intended date from
those bytes alone. Check affected records against the original data source.

If you need a wider range and can discard sub-microsecond precision,
define this instance before deriving the enclosing record's schema.

```scala
import com.sksamuel.avro4s.SchemaFor
import java.time.LocalDateTime
import org.apache.avro.{LogicalTypes, Schema}

given SchemaFor[LocalDateTime] = SchemaFor[LocalDateTime](
  LogicalTypes.timestampMicros().addToSchema(Schema.create(Schema.Type.LONG)))
```

Microseconds cover roughly 292,000 years on either side of the epoch.
Both encodings use a `long`, but changing units changes its meaning.
Data files carry the writer schema in their header. For raw binary and
the default Kafka `GenericSerde`, coordinate both ends before switching
writers. Use a separate topic or a versioned schema identifier if old
and new messages must coexist. Decode historical messages with the
original schema, then re-encode the values in the new unit.

## Reader schemas

Binary, data-file and JSON streams reject reader schemas that would silently change
known timestamp or time units, decimal scales, or decimal text/bytes meaning.
The check follows Avro resolution through aliases, unions, arrays and maps,
ignoring fields omitted by the reader. A mismatch raises
`Avro4sConfigurationException` when you build the stream. For a record,
the error identifies the original writer field, even when the reader
renamed it with an alias. An unannotated writer can still be read with
an annotated reader schema. Use matching logical units or read with the
writer schema and convert the Scala value explicitly.

The check runs once per stream. Equal schemas skip it. For differing
schemas, avro4s skips the extra resolver pass when neither schema has
logical annotations or nested records. Otherwise the check resolves the
schemas before reading, which can also evaluate reader defaults. This
cost matters most when opening a stream for each message. The default
Kafka serde uses the same schema for both sides.

Data files always use the writer schema from their header. The old writer-schema
argument remains accepted for source compatibility but is ignored, including when
no reader schema is supplied.

The existing `timestamp-nanos` representation of `LocalDateTime` and
`nanos-of-the-day` representation of `LocalTime` now work after a schema has been
parsed from a file, without an explicit reader schema. Names are recognized only
on the required `long` physical type. No global Avro logical-type registration is
performed and derived schemas are unchanged.

## Arithmetic limits

Timestamp encoding in microseconds and nanoseconds now throws
`ArithmeticException` when the represented integer lies outside signed 64-bit
range. Both endpoints remain valid, including fractional timestamps before the
epoch. Microsecond encoding still discards sub-microsecond precision. Time
decoding also rejects multiplication overflow rather than accepting a wrapped
value. Generic and direct codecs use the same arithmetic.
