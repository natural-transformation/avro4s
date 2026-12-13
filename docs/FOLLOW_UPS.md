# 5.4.0 follow-up decisions

This checklist records the changes reviewed after #23–#26. The
[release notes](RELEASE_NOTES_5.4.0.md) describe how to upgrade from 5.3.0.

## Review status

All PRs from #27 through #52 had merged by
[`48bfacba`](https://github.com/natural-transformation/avro4s/commit/48bfacbac824825a670cd5f8c3c8073cce1d77f4).
The schema-resolution changes in #30 landed before #35, satisfying that
dependency. The [composite defaults](composite-defaults.md) review uncovered
two pre-existing codec issues. The [candidate comparison](../benchmarks/results/candidate-5.4.0/README.md)
measures `5298616c`, including both fixes, against 5.3.0. It predates the
additional changes in the [release audit](#release-audit-after-44).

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
| [#40](https://github.com/natural-transformation/avro4s/pull/40) | Release notes | Link each compatibility change to its migration guidance. |
| [#41](https://github.com/natural-transformation/avro4s/pull/41) | Post-merge measurements | Compare #25 with #26 already included. Keep Java 21 as the build baseline. The 11-case comparison does not justify switching JDKs for speed. |
| [#42](https://github.com/natural-transformation/avro4s/pull/42) | Optional narrow numbers | Use Avro ints for present optional bytes and shorts. Preserve scalar representations and custom encoders. |
| [#43](https://github.com/natural-transformation/avro4s/pull/43) | Transient fields | Report invalid transient parameters in both decoding modes. Keep explicit defaults opt-in. |
| [#44](https://github.com/natural-transformation/avro4s/pull/44) | Release checks | Read 5.3.0 data and measure the merged candidate in both benchmark orders. |

## Release audit after #44

The fixes in #45–#49, #51 and #52 landed before #50. The merged tree at
`48bfacba` matched the [combined build tested on Java 25](https://github.com/natural-transformation/avro4s/pull/50).
It passed 1,452 ScalaTest examples, 187 ScalaCheck properties with 100 cases
each and 258 JMH smoke cases. The smoke tests verified fixture execution.
Use fresh measurements for performance claims about the final code.

On Java 21, a consumer exercised Core, Cats and Kafka together using the
published snapshot. Clients compiled against 5.3.0 also exercised JSON stream
copying, timestamp defaults, `Either` alternatives and mapped record defaults.

| PR | Symptom | Regression check |
| --- | --- | --- |
| [#45](https://github.com/natural-transformation/avro4s/pull/45) | A map with distinct keys that encode to identical text can overstate its block length. | Compare against the generic writer and read the following value across the eight-entry boundary. |
| [#46](https://github.com/natural-transformation/avro4s/pull/46) | A missing timestamp receives the wrong unit, dates wrap, or a present optional millisecond time fails to write. | Resolve old records with microsecond and nanosecond defaults, check day limits and read both optional branches. |
| [#47](https://github.com/natural-transformation/avro4s/pull/47) | A client compiled against 5.3.0 can fail on JSON stream copy or lose a field decoder method. | Exercise the old JVM signatures, two-field extractor and copies with explicit and inferred readers. |
| [#48](https://github.com/natural-transformation/avro4s/pull/48) | An `Either` value can change sides, take a default or fail on a narrow integer write. | Check boxed narrow numbers and raw byte arrays. Compare generic and direct codecs to independent union tags, including dates beside a custom long schema. |
| [#49](https://github.com/natural-transformation/avro4s/pull/49) | A field mapper loses nested values and defaults, or schema copies lose metadata. | Resolve old records with overlapping union alternatives and mapped float defaults. Check typed codecs, field order, aliases, logical types and recursive references. |
| [#51](https://github.com/natural-transformation/avro4s/pull/51) | Prepared enum functions can fail Java serialization. | Copy derived and explicit functions and direct codecs before and after use. Verify ordinals and lazy custom subtype preparation. |
| [#52](https://github.com/natural-transformation/avro4s/pull/52) | Derived schemas with small long or float defaults compare unequal to parsed schemas. | Check schema equality and decode old records with both schemas, including nested defaults and floating-point edge cases. |

**Upstream issue.** [AVRO-4361](https://issues.apache.org/jira/browse/AVRO-4361)
affects Avro 1.12.2. Track the proposed fix in
[apache/avro#4047](https://github.com/apache/avro/pull/4047).
[#50](https://github.com/natural-transformation/avro4s/pull/50)
verifies that the [writer-schema workaround](array-promotion.md)
also covers maps whose value records gain fields. Test both reader modes with
compact data, preserve map keys and check that truncated inputs still fail.
Do not disable collection size checks to make valid input pass.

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
- The [master workflow after #50](https://github.com/natural-transformation/avro4s/actions/runs/49123182857)
  passed Java 21 and 25 validation and published the signed 5.4.0 snapshot
  for `48bfacba`. Verify final release publication separately on Maven Central.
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
