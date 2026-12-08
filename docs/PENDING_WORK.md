# Pending improvement work

Java 21 and Java 25 are both supported targets. Keep published bytecode and API
usage compatible with Java 21. Supporting 25 does not replace support for 21.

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
   specialization cannot support the complete contract.
3. **Broaden benchmark coverage.** `CoverageBenchmarks.scala` now covers a
   30-field record with strings, sealed traits (record union and case-object
   enum), present and absent options, and evolving writer schemas (older,
   reordered, alternating and Avro-resolved binary). Their reference baseline
   still has to be measured with the Nix JDK on the controlled machine. Still
   missing: reference values (shared object graphs) and representative streaming
   payloads (`AvroOutputStream`/`AvroInputStream` over many records).
4. **Retain rejected experiments as deferred work.** Generic iterator collection
   decoding, indexed-sequence encoding and map presizing had regressions or
   inconclusive measurements. Revisit only with a new hypothesis and evidence
   across empty, small and large inputs.
5. **Fix the case-object enum decoder (tests first, separate from benchmark
   changes).** In `decoders/sealedtraits.scala`:
   - Symbols map to subtypes by position in the schema passed to `decode`, not
     by name. Prepared with writer symbols `[Red, Purple, Green]` for a trait of
     `Red` and `Green`, `Purple` decodes as `Green` and `Green` throws
     `NoSuchElementException` (reproduced 2026-12-08).
   - Every decoded value prepares the subtype decoder again
     (`tc.decode(value.getSchema)`); `SealedTraitBenchmarks.decodeSealed`
     includes that cost. Prepare once per symbol, then measure.

For every Scala optimization, add tests/benchmarks first, measure the unchanged
baseline, implement the candidate, then retain it only when correctness and the
measured tradeoffs justify the change. Keep compiler, dependency and JDK changes
separate from codec changes when attributing performance results.

## Maintenance

- Verify production signing credentials and Central upload after merge. The [master run after PR #16](https://github.com/natural-transformation/avro4s/actions/runs/42457082302)
  stopped at `Import GPG key`. This update upgrades the action and validates
  local signed publication with a disposable key; production GPG import and
  Central's authenticated upload/release remain a separate release check.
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
  - `AvroDataInputStream.tryIterator` skips the rest of a block after an
    `AvroRuntimeException` without reporting the skipped records.
  - `RecordDecoder` turns a `GenericData.EnumSymbol` into a case class by passing
    magnolia `Param` objects as field values.
  - `TransientFieldDecoder` reuses one memoized Scala default for every record.
- Rerun the complete resolved dependency vulnerability scan regularly and when
  dependencies change. A clean scan means no known matching advisories in that
  database at scan time, not immunity from future discoveries.

The historical performance evidence in `benchmarks/results` identifies the old
dependency graph. After dependency updates, collect a fresh baseline before
claiming further performance gains.
