# Scalar decoder compatibility

The default 5.x string decoder preserves zero padding in Avro FIXED values.
Applications that treat trailing zeros as padding can opt in:

```scala
import com.sksamuel.avro4s.Decoder
import com.sksamuel.avro4s.decoders.ZeroPaddedStringDecoder

given Decoder[String] = ZeroPaddedStringDecoder
```

This decoder removes trailing NUL characters only when the prepared schema is
FIXED. STRING and BYTES keep their original behavior. It works with generic and
binary reads, retains internal NULs, and does not mutate the input. Avro FIXED does
not store the original text length, so genuine trailing NULs cannot be distinguished
from padding: opting in discards both. Do not opt in if trailing NULs carry meaning.
The ordinary `Decoder[String]` remains unchanged.

Unsupported inputs to `UTF8Decoder` and `CharSequenceDecoder`, including null, now
throw `Avro4sDecodingException` with the decoder name and runtime input type instead
of `MatchError`. The exception's `value` retains the offending value. Their supported
representations and successful results are unchanged.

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

Tests retain the vanilla failure evidence, verify that both fixed paths avoid the
thread cache and release schemas after their readers are discarded, and cover
aliases, defaults, numeric promotion, reuse, schema changes and overridden field
hooks. Existing fast-reader release tests remain applicable.

Relevant upstream implementation: [GenericDatumReader in Avro 1.12.2](https://github.com/apache/avro/blob/release-1.12.2/lang/java/avro/src/main/java/org/apache/avro/generic/GenericDatumReader.java).
