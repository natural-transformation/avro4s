# Pending improvement work

Java 21 and Java 25 are both supported targets. Keep published bytecode and API
usage compatible with Java 21. Supporting 25 does not replace support for 21.

The [5.4.0 follow-up checklist](FOLLOW_UPS.md) tracks fixes, regression tests
and compatibility decisions, including the release audit after #44. Check
the linked PRs for current merge status.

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
   Review the [old enum data](../README.md#old-enum-data) cases before changing
   symbol order, including Scala enums extending `java.lang.Enum` and case names
   that coincide with the enum name. Renamed field defaults and legacy Java enums
   in `Either` are covered by #32 and #33.
6. **Give the tests less to compile.** They need more than sbt's 1 GB of memory, so
   `.jvmopts` gives it 3 GB. Most of it is derived codecs in `codecs/`.
7. **Broaden benchmark coverage.** Reference values (shared object graphs) are still
   missing.

For every Scala optimization, add tests/benchmarks first, measure the unchanged
baseline, implement the candidate, then retain it only when correctness and the
measured tradeoffs justify the change. Keep compiler, dependency and JDK changes
separate from codec changes when attributing performance results.

## Maintenance

- See the [release checklist](FOLLOW_UPS.md#release-boundaries) for the verified
  snapshot publication. Verify final Central publication separately as part of
  the release procedure.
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
  fields by name and `@AvroAlias`. Raw records also match union branches for
  [writer units and numeric conversions](codec-migration.md#decimals-time-and-numeric-conversions).
  Schema-only defaults (a reader field default with no Scala default), enum
  symbol defaults and full Avro resolution remain separate work.
- Track [AVRO-4361](https://issues.apache.org/jira/browse/AVRO-4361) on an
  Avro upgrade. Keep bounds checks enabled. Use the [writer-schema recipes](array-promotion.md)
  for affected arrays and maps until the fast and classic readers both pass
  the collection and truncation tests.
- Keep [strict decoding](strict-decoding.md) opt-in in 5.x. It rejects invalid
  present values and explicit nulls for Boolean and Byte. A change to the default
  policy needs a major-version migration plan. [Fixed-string padding](decoder-compatibility.md)
  must remain explicit because the original string length is unknown.
- The other codec reports from the #25 and #26 baseline have fixes in the
  [review checklist](FOLLOW_UPS.md#review-status). These include data-file
  recovery, logical units, decimal and composite defaults, transient fields,
  buffer ranges, scalar and Cats codecs, Kafka cleanup, tuples, enum payloads,
  recursive readers and the legacy benchmarks.
- Rerun the complete resolved dependency vulnerability scan regularly and when
  dependencies change. A clean scan means no known matching advisories in that
  database at scan time, not immunity from future discoveries.

The historical performance evidence in `benchmarks/results` identifies the old
dependency graph. After dependency updates, collect a fresh baseline before
claiming further performance gains.
