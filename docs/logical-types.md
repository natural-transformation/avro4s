# Logical units in streams

Binary, data-file and JSON streams reject reader schemas that would silently change
known timestamp or time units, decimal scales, or decimal text/bytes meaning.
The check follows Avro resolution, including aliases, unions, arrays and maps;
fields omitted by the reader are ignored. It runs when the stream is constructed.
An unannotated schema can still be interpreted with an annotated reader schema,
as before. There is no implicit unit conversion: use matching logical units or
read with the writer schema and convert the Scala value explicitly.

Data files always use the writer schema from their header. The old writer-schema
argument remains accepted for source compatibility but is ignored, including when
no reader schema is supplied.

The existing `timestamp-nanos` representation of `LocalDateTime` and
`nanos-of-the-day` representation of `LocalTime` now work after a schema has been
parsed from a file, without an explicit reader schema. Names are recognized only
on the required `long` physical type. No global Avro logical-type registration is
performed and derived schemas are unchanged.

Timestamp encoding in microseconds and nanoseconds now throws
`ArithmeticException` when the represented integer lies outside signed 64-bit
range. Both endpoints remain valid, including fractional timestamps before the
epoch. Microsecond encoding still discards sub-microsecond precision. Time
decoding also rejects multiplication overflow rather than accepting a wrapped
value. These checks intentionally replace previously silent corruption; generic
and direct codecs use the same arithmetic.

Avro 1.12.2 still has a separate array-promotion limitation: both of its reader
modes reject short integer arrays promoted to float/double when the input's
remaining length is known. Its allocation check uses the reader's element width,
not the writer's. A Nix-managed experiment with writer `array<int>`, reader
`array<double>` and binary bytes `[6, 2, 4, 6, 0]` (the values `[1, 2, 3]`) failed
in both modes with `Collection claims 3 elements with at least 8 bytes each`.
Fixing writer-aware collection sizing is deferred; these changes do not disable
Avro's input-size or allocation checks.
