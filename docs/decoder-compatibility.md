# Scalar decoder compatibility

The default 5.x string decoder preserves zero padding in Avro FIXED values.
Applications that treat trailing zeros as padding can opt in with a local decoder.

```scala
import com.sksamuel.avro4s.Decoder
import com.sksamuel.avro4s.decoders.ZeroPaddedStringDecoder

given Decoder[String] = ZeroPaddedStringDecoder
```

This decoder removes trailing NUL characters only when the prepared schema is
FIXED. It works with generic and binary reads, retains internal NULs and leaves
the input unchanged. Avro FIXED stores no original text length. Opting in
discards genuine trailing NULs as well as padding. Keep the default decoder
if trailing NULs carry meaning.

All other schema types use the ordinary string reader. Plain STRING values
keep the direct binary path, including as map values.

## Decoding errors

Unsupported inputs to `UTF8Decoder` and `CharSequenceDecoder`, including null,
now raise `Avro4sDecodingException` with the decoder name and input type.
These cases previously raised `MatchError`. A null passed to `StringDecoder`
now raises `Avro4sDecodingException` in place of `NullPointerException`.
This also applies to `UUIDDecoder` and `ZeroPaddedStringDecoder`, which
delegate null inputs to `StringDecoder`. The exception's `value` retains the
offending input. Decoding a nullable value as an `Option` still yields `None`
for null.

## Recursive-schema retention

Vanilla Avro 1.12.2 classic reading retains recursive schemas: its thread-local
resolver cache has weak schema keys but strong resolver values, and a resolver's
field-order array can lead back to its recursive reader schema. A characterization
test confirms that identity path without depending on GC timing.

For recursive reader schemas only, `ReleasingData` and `DefaultAwareDatumReader`
now use a reader-owned resolving decoder. Fast reading and nonrecursive classic
reading still delegate to Avro. Binary, JSON and data-file generic reader creation
uses `ReleasingData`. The owned resolver disappears with its reader; changing
writer or reader schemas invalidates it. Recursive reads on one reader are
serialized so different threads cannot concurrently mutate its resolver.

The implementation follows the pinned `GenericDatumReader.read` bytecode:
begin the collection allocation scope, apply writer aliases, configure the resolver,
call the existing protected virtual `read`, drain, and always end the allocation
scope. Consequently subclass field/default hooks remain active. No reflective cache
clearing or process-wide policy is used in production.

Tests exercise binary, JSON and data files with Avro's fast reader both enabled
and disabled. Each stream reads two recursive records with aliases, defaults
and numeric promotion. After each record the tests check that the thread cache
contains neither the reader schema nor the JSON reader's array wrapper.
Separate tests cover schema release, reader reuse, schema changes and overridden
field hooks.

Relevant upstream implementation: [GenericDatumReader in Avro 1.12.2](https://github.com/apache/avro/blob/release-1.12.2/lang/java/avro/src/main/java/org/apache/avro/generic/GenericDatumReader.java).
