# Strict record decoding

Use `Decoder[Event].strict` at the root of a read when a present field that cannot
be decoded must fail instead of taking its Scala default:

```scala
val strict = Decoder[Event].strict
val decodeRecord = strict.decode(AvroSchema[Event])
val stream = AvroInputStream.binary[Event](using strict)
  .from(bytes).build(AvroSchema[Event], AvroSchema[Event])
```

The original decoder remains compatible: an undecodable field can still take its
Scala default. Strict mode is opt-in in this release. Missing fields continue to
use defaults or the existing absent-value behavior (`Option` becomes `None`).
Strict Boolean and Byte decoders also reject explicit null rather than converting
it to `false` or zero, including through `map` and nested records. Compatible
5.x decoders retain those coercions. An actual `Option` null still becomes `None`.
It does not add general schema validation or change custom decoders that deliberately
accept a value, including their own error recovery.

In the next 5.x release, use
`Decoder[Event].withPolicy(DecodingPolicy.RejectConfigurationErrors)` to
propagate `Avro4sConfigurationException` even through an enclosing default.
When a raw record has a different writer schema, this policy also reports
a failed conversion between incompatible field types, such as a string
read as an int. A successful custom conversion is respected. For example,
a custom `Instant` decoder can interpret a date branch as days and a
timestamp branch as milliseconds. The built-in decoder rejects the date.
If the schemas share a readable union alternative, an invalid value on
another alternative can still take its Scala default. A custom decoder should
signal malformed values with `Avro4sDecodingException` and reserve
`Avro4sConfigurationException` for an incompatible schema or setup.
The default remains `DecodingPolicy.Compatible`. A stricter enclosing policy
still applies to nested decoders.

With only the file header there is no separate reader schema for this
comparison. Use `.strict` to reject any conversion failure. Both strict and
configuration-checking reads can now reject a raw int for `Instant` or
`LocalTime` when the decoder cannot prepare for the writer's unit. Earlier
strict readers could silently apply the prepared unit. In a raw union with
several non-null branches, a plain int uses the scalar reader's conversion
even in strict mode. For example, the default `Instant` reader takes the int in
`[int, timestamp-micros]` as milliseconds.

The policy covers nested records, options, collections, and custom synchronous
composition on generic and direct reads. Direct reads still consume the complete
failed record and expose the original conversion exception at the stream boundary.

## Transient fields

`@AvroTransient` omits a field from the schema. On reads the bare annotation
supplies `None`, even when an optional field has a Scala default. To restore
a non-optional value, request the default explicitly.

```scala
case class Entry(id: Int,
                 @AvroTransient note: Option[String],
                 @AvroTransient(useDefault = true) local: String = "fresh")
```

In both modes a transient parameter that cannot accept `None`, or that
requests a missing default, now fails the record with an
`Avro4sDecodingException` naming the field. Earlier versions could throw a
`ClassCastException` or silently substitute a Scala default for the whole
enclosing record, losing values that were present. Existing schemas and
encoded bytes are unchanged. Direct reads consume the rest of the failed
record before reporting the error.

Derivation checks whether the declared Scala field type accepts `None`.
A value class wrapping an `Option` needs its own boxed value. Use
`@AvroTransient(useDefault = true)` with a default of that value class.
An erased JVM type such as `Object` cannot establish that `None` is valid.

Recompile derived decoders to pick up the type check. When a type argument
is still abstract at derivation, or a hand-built Magnolia context has no
type information, only the built-in option decoder and its strict or
prepared wrappers establish optionality. For a custom decoder in that
situation, provide an explicit Scala default and request it as above.

## Implementation decisions

A strict wrapper scopes the policy to one preparation or read on the calling
thread and restores it in `finally`, including after errors. Nested codecs already
held by a derived decoder therefore need no rederivation. There is no process-wide
setting, and another thread's compatible decoder remains compatible. Prepared
record handlers also remember strictness, so lazy Scala collections retain it when
their elements are forced after the call returns. Apply the
wrapper at the root: it does not propagate to asynchronous work started by a custom
decoder, or change recovery performed outside the wrapped call. Existing record
codecs check the policy at preparation and on failure. Boolean and Byte decoders
also check it for explicit null inputs.

When a record introduces a new writer field schema, its cached field decoder
is prepared under the owning record decoder's policy. A stream that relies on
the data-file header also keeps the policy it had when opened. This prevents
a strict first read from changing later compatible reads, and lets a strict
lazy element prepare its fields after the original call has returned.

`FromRecord` and the prepared decoders used by Kafka can be called from both
policies. They prepare separate functions lazily for each policy in use.
The thread-local marker restores its previous value, including after an
exception. Only a policy enum value or null can remain in the thread-local entry.

Two record fixes apply in both modes. `@AvroTransient(useDefault = true)` now uses
the same default evaluator as ordinary missing fields, so a supported Scala default
runs once for each decoded record. Older or hand-written Magnolia parameters that
expose only a memoized default retain that limitation. Enum symbols can construct
zero-parameter records/singletons; classes with constructor parameters fail with
an `Avro4sDecodingException` instead of receiving Magnolia parameter objects.

Regression coverage: `StrictDecodingTest` exercises generic/direct results, nested
records, lazy collections, missing defaults, stream continuation, serialization, concurrent strict
and compatible calls, transient defaults, and enum rejection.
