# 5.4.0 follow-up decisions

This checklist records the candidate changes reviewed after #23–#26. Each
link is the source of truth for merge status. Do not treat an open PR as part
of a published release. The [release notes](RELEASE_NOTES_5.4.0.md) describe
the candidate and its migration requirements.

## Review status

At `master` commit `71053b77`, #27–#42 have merged.
The schema-resolution changes in #30 landed before #35, satisfying that
dependency. The [composite defaults](composite-defaults.md) review uncovered
two pre-existing codec issues. The [candidate comparison](../benchmarks/results/candidate-5.4.0/README.md)
uses the #43 revision based on that commit. Check the measured tree
against the merge result before release.

Check each PR's CI and approvals before merging. Recheck the combined tree
after changes to common schema and stream code.

| PR | Area | Decision |
| --- | --- | --- |
| [#27](https://github.com/natural-transformation/avro4s/pull/27) | Decimal field defaults | Reject excess precision during derivation. Dropping the default could break reads of older records. Storing text gives incorrect amounts. Preserve 5.3.0 union tags so binary and Kafka readers can distinguish a present amount from null. |
| [#28](https://github.com/natural-transformation/avro4s/pull/28) | Stream boundaries and ownership | Respect buffer views and caller positions. Use the actual scalar encoder and the Cats item schema, and close Kafka streams on failure. |
| [#29](https://github.com/natural-transformation/avro4s/pull/29) | Strict decoding | Opt in at the root decoder. Keep 5.x missing-field and lenient behavior by default. Refresh transient defaults per record. |
| [#30](https://github.com/natural-transformation/avro4s/pull/30) | Logical units and overflow | Reject ambiguous unit changes. Use the actual file header and check signed arithmetic at the limits. |
| [#31](https://github.com/natural-transformation/avro4s/pull/31) | Composite defaults | Convert values recursively. Preserve `Either` indices, including under `Option`. Reject defaults that Avro would resolve to another branch. |
| [#32](https://github.com/natural-transformation/avro4s/pull/32) | Enum safety | Fail before discarding case arguments. Use the derived symbol for renamed defaults. Keep the 5.x positional contract. |
| [#33](https://github.com/natural-transformation/avro4s/pull/33) | Tuples and unions | Prepare tuple children by name and support a record union on the right of Either. Match legacy Java enums by full schema name. |
| [#34](https://github.com/natural-transformation/avro4s/pull/34) | Data-file recovery | Report skipped records and resume at the next verified block. Detect partial counts where Avro's framing state is accessible. |
| [#35](https://github.com/natural-transformation/avro4s/pull/35) | Recursive readers and strings | Use a reader-owned classic resolver for recursive schemas. Keep trailing NUL removal explicit because padding is ambiguous. |
| [#36](https://github.com/natural-transformation/avro4s/pull/36) | Direct projections | Specialize verified ordered projections of built-in scalar fields only. Other layouts keep Avro resolution. |
| [#37](https://github.com/natural-transformation/avro4s/pull/37) | Test compilation | Share repeated test derivations, preserving all inputs and assertions. Retain the 3 GB heap allowance. |
| [#38](https://github.com/natural-transformation/avro4s/pull/38) | UUIDs and benchmark fixtures | Write into the reserved byte array. Keep the unboxed writer macro experimental. Measure repeated references and restore legacy JMH fixtures. |
| [#39](https://github.com/natural-transformation/avro4s/pull/39) | Array and map schema evolution | Until Avro fixes [AVRO-4361](https://issues.apache.org/jira/browse/AVRO-4361), use the writer schema for affected records, nullable elements and floating-point promotions. Widen numbers explicitly. Keep bounds checks enabled. |
| [#41](https://github.com/natural-transformation/avro4s/pull/41) | Post-merge measurements | Compare #25 with #26 already included. Keep Java 21 as the build baseline. The 11-case comparison does not justify switching JDKs for speed. |
| [#42](https://github.com/natural-transformation/avro4s/pull/42) | Optional narrow numbers | Use Avro ints for present optional bytes and shorts. Preserve scalar representations and custom encoders. |
| [#43](https://github.com/natural-transformation/avro4s/pull/43) | Transient fields | Report invalid transient parameters in both decoding modes. Keep explicit defaults opt-in. |

## Property tests

ScalaCheck runs alongside the example tests in each module. Use the same
seed that ScalaCheck prints for a failure to reproduce it. The benchmark
project has its own test task outside the root aggregate.

```sh
nix develop .#java21 --command sbt -batch 'testOnly *Properties' 'benchmarks/test'
```

The shared codec properties compare the direct binary paths with Apache
Avro and the generic codecs. Each change adds cases for its own behavior
and compatibility. Release migration tests cover existing writer schemas,
including aliases, defaults, old enum data and JSON record boundaries.
They also check record conversion after serialization, annotation metadata,
field mapping and merging schemas.

## Integration evidence before the ScalaCheck additions

All thirteen branches merged locally without conflict on the master tree at
`0c6c0443`. On the combined tree the Java 25 Nix shell passed 1,280 core,
6 Cats and 29 Kafka tests. Benchmark compilation and four legacy smoke
cases also passed. The smoke cases test fixture execution, not speed.

```sh
nix develop .#java25 --command sbt -batch test 'benchmarks/Jmh/compile' \
  'benchmarks/Jmh/run -wi 0 -i 1 -r 100ms -f 1 -foe true benchmarks.Encoding.* benchmarks.Decoding.*'
```

## Performance evidence

The [post-merge benchmarks](../benchmarks/results/merged-2026-12/README.md)
compare `c2f7f576` (the #26 reader-cache fix) with `0c6c0443` (the #25
direct codecs). The report covers 224 shared cases and nine additional
direct API cases. Allocation fell by at least half in 96 of the
206 cases with measurable allocations. Median time fell 24.7%. Both timings
that rose by over 10% changed direction on the reverse-order repeat. The
workstation remained shared, so the timing evidence does not establish a
quiet-machine guarantee. Use a reserved host for finer-grained decisions.
The [raw results and tables](../benchmarks/results/merged-2026-12/)
exclude changes from #27 onward.

## Release boundaries

- Keep name-based enum mapping and strict decoding opt-in for 5.x. Changing
  defaults requires a major release, historical fixture checks and a
  migration plan. Do not reinterpret a historical writer schema by guessing
  whether its symbols happen to match Scala case names.
- Keep primitive specialization in the benchmark module until a general
  implementation can preserve runtime ordering, annotations, custom codecs,
  failure semantics and serialization. The fixed fixtures measure headroom.
- Keep the original experimental worktree and its local handoff archive.
  They contain uncommitted source, patches and measurements. Only reviewed
  code, decision records and reproducible evidence belong in the repository.
- The [master workflow after #31](https://github.com/natural-transformation/avro4s/actions/runs/49083302006)
  completed validation, signing and snapshot publishing. The
  [post-#42 run](https://github.com/natural-transformation/avro4s/actions/runs/49089100376)
  skipped publication after Maven Central rate-limited the Java 21 job.
  Verify the [master workflow](https://github.com/natural-transformation/avro4s/actions/workflows/master.yml)
  on the merged release commit. Snapshot publication is separate from
  a final release.
- Keep upstream-dependent build replacements and the compatibility work
  reserved for a future major version on the [maintenance list](PENDING_WORK.md).
  They are outside this release's codec changes.
- Preserve the file header as the authority for the writer schema, even when
  callers pass a historical writer argument. Keep string decimals textual and
  retain lazy Scala collection semantics. The older experiments identified
  these behaviors, but changing them globally would break existing users.
- Do not infer missing Avro enum symbols, alter historical Scala-to-Java enum
  symbol order, or guess a generic record's schema-only default. Generic record
  resolution beyond the existing aliases and Scala defaults, recursive Scala
  derivation and value-class derivation need separate API and migration designs.
- The fixed-string decoder cannot infer an original length. Removing padding
  remains opt-in.
- Avro 1.12.2 can reject valid arrays in both readers and maps in the classic
  reader when the reader schema implies larger items. Recheck the #39 fixtures
  on an Avro upgrade before retiring the [writer-schema workarounds](array-promotion.md).
