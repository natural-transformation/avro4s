# Pending improvement work

Java 21 and Java 25 are both supported targets. Keep published bytecode and API
usage compatible with Java 21. Supporting 25 does not replace support for 21.

The [5.4.0 follow-up checklist](FOLLOW_UPS.md) maps the issues below to
reviewable changes, compatibility decisions and tests. The issue descriptions
record the baseline after #25 and #26. Check the linked PR before starting
another implementation of the same item.

## Performance work

1. **Compare Java 21 and Java 25.** Run the same compiled benchmark artifacts on
   both Nix-managed JDKs, with matching vendor, hardware, heap and measurement
   settings. Include allocation and binary codec measurements. Compatibility
   tests are not evidence of a performance improvement.
2. **Investigate Scala 3 record specialization.** The fixed-schema handwritten
   references in `benchmarks/performance` suggest headroom, not a proven general
   macro speedup. Write semantic tests and benchmarks before implementation;
   preserve runtime schema ordering, renamed/transient fields, defaults, recursive
   types, custom codecs and wrapper serialization. Retain a general fallback if
   specialization cannot support the complete contract. With the direct binary
   codecs, what is left to win are the boxes of primitive fields.
3. **Read directly when the schemas differ.** The direct binary codecs are used only
   when the writer and the reader schema are equal. With a reader schema that only
   leaves out fields, they could be used too.
4. **Retain rejected experiments as deferred work.** Map presizing, and those in
   `benchmarks/PERFORMANCE.md`, had regressions or inconclusive measurements. Revisit
   only with a new hypothesis and evidence across empty, small and large inputs.
5. **Match enum symbols by name by default, in the next major version.** The
   derived codecs of 5.x match them by position (`EnumMapping.LegacyPositional`),
   so a schema with its symbols in another order gives other values without an
   error. `EnumCodec(EnumMapping.ByName)` is opt-in until then (decided
   2026-12-10). `EnumFixtureTest` pins both with files from a released version.
   Three things in derived schemas then need a change too. An `@AvroName` of a case
   that is also the name of its enum is ignored. A Scala 3 enum that extends
   `java.lang.Enum` gets the schema of a Java enum, without `@AvroName` and
   `@AvroSortPriority`; with the second, the derived codec writes wrong symbols. The
   default of an enum field is the Scala name of the case, and not its `@AvroName`.
   A Java enum that an older version of Avro generated is read by name, but not yet
   in an `Either`: `TypeGuardedDecoding` does not know it.
6. **Give the tests less to compile.** They need more than sbt's 1 GB of memory, so
   `.jvmopts` gives it 3 GB. Most of it is derived codecs in `codecs/`.
7. **Broaden benchmark coverage.** Reference values (shared object graphs) are still
   missing.

For every Scala optimization, add tests/benchmarks first, measure the unchanged
baseline, implement the candidate, then retain it only when correctness and the
measured tradeoffs justify the change. Keep compiler, dependency and JDK changes
separate from codec changes when attributing performance results.

## Maintenance

- The [master run after PR #25](https://github.com/natural-transformation/avro4s/actions/runs/48893269472)
  passed signing and snapshot publication. Verify final Central publication
  separately as part of the release procedure.
- Retire the custom sbt bootstrap once an upstream sbt release includes the
  patched Log4j, JLine and shaded Coursier dependencies. Prove the replacement
  with the actual-classpath audit before removing the Nix wrapper.
- Return Java 21 to the standard nixpkgs package once it includes the October
  2026 security release or newer; keep both JDK matrix jobs passing.
- Coordinate an sbt-sonatype upgrade with sbtix: their newer versions currently
  select incompatible uPickle major versions in the shared plugin classpath.
  Preserve the existing publishing commands and validate the release path.
- Keep benchmark compilation and fixture smoke checks in the Java 21/25 CI matrix.
  Use a controlled machine for performance comparisons; shared-runner timings
  should not become pass/fail performance thresholds.
- Schema evolution follow-ups. `SchemaEvolutionTest` is live again; byte streams
  with a reader schema use Avro's resolver, and the GenericRecord path matches
  fields by name and `@AvroAlias`. Still not covered on the GenericRecord path:
  schema-only defaults (a reader field default with no Scala default), enum symbol
  defaults and union branch matching. Add tests first if a user needs them.
- Pre-existing decoding issues found in the schema-evolution review:
  - `SchemaFieldDecoder.tryDecode` replaces a present but undecodable value with
    the Scala default instead of failing. Decided (2026-12-08): add strict decoding
    as an opt-in in a separate PR, and make it the default in the next major. Keep
    the lenient path until then: it lets readers survive a writer adding an enum
    symbol (`color: Color = Red` reads an unknown `Purple` as `Red`).
  - `AvroDataInputStream` skips the rest of a block after a first record that
    cannot be read, without reporting the skipped records. After a later record
    that cannot be read it ends, so the blocks after it are not read either. To
    read the file block by block, with `nextBlock`, would let it go on with them.
  - `AvroDataInputStream` does not notice a file that is cut off inside the first
    number of a block, its count of records. Avro reports that as the end.
  - A `BigDecimal` default is wrong through a reader schema. The derived schema
    has its text as the default, and Avro takes that for the unscaled bytes:
    `fee: BigDecimal = 0` is read as 0.48. The fix changes derived schemas.
  - With a reader schema, binary and data streams read a timestamp, time or
    decimal in the unit of the reader schema, not the one it was written in.
  - Avro 1.12.2 cannot read a short list of whole numbers as `float` or `double`
    from a byte array: "Collection claims 3 elements with at least 8 bytes each".
    It expects the size of the reader's numbers. JSON streams are not affected.
  - The `Boolean` and `Byte` decoders read null as `false` and 0.
  - A data file with a `LocalDateTime` or `LocalTime` needs a reader schema. The
    decoders know only avro4s's own logical type objects, and a schema from a
    file does not have those.
  - A case of a Scala 3 enum with parameters is written as a symbol, so its
    parameters are lost. `EnumCodec` does not compile for such an enum; the
    derived encoder writes it.
  - The cats decoders of `NonEmptyList`, `NonEmptyVector` and `NonEmptyChain` give
    the schema of the array to the decoder of the elements. So records and enums
    in them can be written but not read.
  - `RecordDecoder` turns a `GenericData.EnumSymbol` into a case class by passing
    magnolia `Param` objects as field values.
  - `TransientFieldDecoder` reuses one memoized Scala default for every record.
- Pre-existing issues found while making the direct binary codecs. They still behave the same:
  - Recursive schemas can still be retained with Avro's fast reader disabled or
    with `DefaultAwareDatumReader`. Streams and direct codec fallbacks use
    `ReleasingData` to avoid retaining schemas in Avro's fast reader cache.
  - `ByteBufferHelper.asArray` returns the whole backing array, and ignores the
    position, the limit and the offset of the buffer.
  - Tuple encoders prepare element `i` with the schema of field `i`, but put values by
    the names `_1`, `_2` and so on. So a tuple schema in another order mixes them up.
  - `Either[A, B]` fails at preparation when `B` is a sealed trait of records.
  - A string in a fixed schema keeps its zeros when it is read.
  - Timestamps in microseconds and nanoseconds overflow without an error far from now.
  - Schema derivation fails for some defaults: `Short`, `Byte`, `LocalDate`, `Either`,
    lists of case classes.
  - `GenericSerde` does not close its stream when reading or writing fails.
  - A data file of single values, and not records, does not use the encoder. So a
    file of `UUID` or `Instant` fails, and a custom encoder is ignored. A binary
    stream of them works.
  - The benchmarks `benchmarks.Encoding` and `benchmarks.Decoding` do not run.
- Rerun the complete resolved dependency vulnerability scan regularly and when
  dependencies change. A clean scan means no known matching advisories in that
  database at scan time, not immunity from future discoveries.

The historical performance evidence in `benchmarks/results` identifies the old
dependency graph. After dependency updates, collect a fresh baseline before
claiming further performance gains.
