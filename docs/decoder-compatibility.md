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

## Remaining recursive-schema retention

A deterministic characterization test confirms retention with the pinned Avro
1.12.2 classic reader, including `DefaultAwareDatumReader`. After reading a recursive
`Node`, the current thread's `GenericDatumReader.RESOLVER_CACHE` contains a resolver
whose field-order array leads back to that same schema through `next: [null, Node]`.
The cache has weak schema keys but strong resolver values, so this path keeps the
key alive. `ClassicSchemaRetentionTest` checks the identity path directly, then
removes its own cache entry; it does not depend on GC timing.

No retention fix is included here. Avro's resolver cache is private, static and
thread-local, and `getResolver` is final. Clearing it reflectively during every read
would change shared cache behavior. Enabling fast reading on the default-aware
reader would also bypass its overridden field/default handling. Either approach
needs separate compatibility and performance work; the ordinary fast-reader fix
in `ReleasingData` does not cover this classic cache.

Relevant upstream implementation: [GenericDatumReader in Avro 1.12.2](https://github.com/apache/avro/blob/release-1.12.2/lang/java/avro/src/main/java/org/apache/avro/generic/GenericDatumReader.java).
