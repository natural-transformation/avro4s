# Scala codec performance

## Floating-point arrays

Binary streams, Avro data files and the Kafka serde can copy blocks of built-in
`Array[Float]` and `Array[Double]` values in little-endian order. In the initial
64-record batch trial, binary round trips at 128, 1,024 and 4,096 elements
reached 4.03× to 8.44× the original throughput. The
[experiment report](results/floating-point-arrays/README.md) includes the raw
measurements, discarded approaches and a separate comparison of the review
changes for large arrays, trailing fields and Java serialization.

## Direct binary codecs (December 2026)

avro4s writes Scala values straight to Avro's binary encoder, and reads them straight from its decoder. Before, it
built a tree of generic Avro objects for every record. In the [original measurements](results/allocation-2026-12/README.md),
the median benchmark took 27% less time, and an `Order` in the Kafka serde allocated over 90% less.
These runs predate the review fixes for overlapping Kafka calls, collection encoding, UUID limits and failed writes.

The [post-merge comparison](results/merged-2026-12/README.md) measures the merged direct codecs against a
baseline that already includes the reader-cache fix. It also compares Java 21 and 25 on the same compiled classes.

The [5.4.0 candidate comparison](results/candidate-5.4.0/README.md) checks ten
public API workloads against 5.3.0. The [projection benchmarks](../docs/direct-projection.md)
measure the separate effect of skipping fields.

You do not have to change your code: binary and data file streams and `GenericSerde` do this by themselves.

### What changed

| Change | Where |
| --- | --- |
| Write and read without generic objects | `DirectWriter`, `DirectReader`, `encoders/Direct*`, `decoders/Direct*` |
| Reuse prepared codecs across successive Kafka messages | `GenericSerde`, `PreparedEncoder`, `PreparedDecoder` |
| Build a case class without an array and a tuple of its values | `decoders/RecordConstruction` |
| Hand on boxed numbers, and not unbox and box them again | `encoders/PrimitiveBoxes` |
| Read a byte array in place, without a buffer of 8 KB | `ByteArraySource` |
| Derive schemas with fewer regular expressions and exceptions | `schemas/`, `typeutils/` |

### When the direct path is not used

Then avro4s builds generic objects, as before.

- JSON streams, and generic records (`ToRecord`, `FromRecord`).
- The schemas differ and require Avro resolution. A subset of
  [ordered scalar projections](../docs/direct-projection.md) can be read directly.
- When reading: the schema has the fields in another order than the class. Decoders and defaults run in the order of the
  class, and a direct reader could only run them in the order of the data.
- Reading an `Either` or an `Option` of a sealed trait, writing a `Set`, and the types of avro4s-cats.
- Writing a field declared as `Seq` preserves lazy evaluation by encoding each element as it is forced.
  Fields declared as `List` or `Vector` still use direct writers.
- When writing maps, only built-in string, boolean and primitive numeric encoders run in wire order. Other values
  are encoded in Scala iteration order first, so custom encoders see the same inputs in the same order.
- When reading maps with custom, mapped or composite value decoders, Avro first resolves duplicate keys.
  The value decoder then runs once per surviving entry in the generic reader's iteration order.
  Maps with supported built-in scalar decoders still use the direct reader.
- Your own `Encoder` or `Decoder`, or a subclass of one of avro4s, for the values that it handles. It keeps working. To make
  it faster, override `directWriter` or `directReader`; `DirectWriter` and `DirectReader` say what they have to do.
- Logical type conversions are registered with `GenericData.get`: nothing is written directly, and the values that they convert are not read directly.

### What is different

The results are the same, and so are the bytes. These differences remain:

- When the data ends or is corrupt inside a record, your decoders may have run for its first fields.
- `AvroInputStream.binary[T].from`, with an array or a `ByteBuffer`, reads the bytes in place. Do not change them until
  everything is read.
- There, and in `GenericSerde`, data that is cut off or corrupt can fail with another exception, and the iterator can end earlier.
- `GenericSerde` takes the schema of its `SchemaFor` when it is made. A `SchemaFor` whose schema changes later does not change it.
  Successive calls reuse the prepared codec. Overlapping calls to the serializer or deserializer prepare
  separate functions so each call has its own working state.
- When two values of a record fail, the error can be that of the other one. When a custom encoder returns a value that does
  not fit its schema, Avro's error no longer names the field.
- A map whose keys are not valid UTF-8 can keep another value for a key.
- Codecs that were serialized with Java by an older version cannot be read.
- An open stream keeps the bytes of the longest text that it has read.
- If each message has a stream of its own, two kinds of messages allocate more than before: several strings of 100 to 1,000
  characters (up to 60% more, when writing), and a class that leaves out about 20 list fields of its schema (when reading).

### How it was checked

The original comparison covered several million random cases, including damaged data, missing, renamed
and reordered fields, and code that fails. The tests in `codecs` compare the direct and generic paths.
Regression tests also cover multiple failures in one record, lazy sequences, custom map codecs,
Avro's string length limit for UUIDs and simultaneous calls to a Kafka serde.

### Tried, and not kept

- Reusing the objects of Avro's generic reader: only 23% less allocation when reading.
- Keeping field values inside the encoded record, without an array: 8% to 12% fewer bytes, but writing got 20% to 35% slower.
- Presizing maps: it can change the order of the entries, and so the bytes.
- One cache of prepared codecs, or a `ThreadLocal`: threads would share codecs without knowing it.
- A class of its own for the function that encodes a record: the JVM compiled it worse than a plain function.

What is left when an `Order` is written directly are mostly the boxes of its fields. Only a macro could avoid them.

### Reproduce

Run each version at least twice, with nothing else running. For the version before, copy `benchmarks` and `build.sbt` into it,
and take out the nine benchmarks of `DirectReader` and `DirectWriter`.

```bash
nix develop --command sbt 'benchmarks/Jmh/run -f 1 -wi 3 -w 500ms -i 5 -r 500ms -prof gc -foe true -rf json -rff /tmp/result.json benchmarks.performance.*'
```

`MessageSizeBenchmarks.scala` has long strings, small maps, files and tiny messages, which one typical record does not show.

## Codec preparation (an earlier change)

This patch reduces repeated codec preparation and intermediate allocations while
keeping Scala 3.3.7, Avro 1.11.5 and the JDK 21 target unchanged. See
[the measured comparison](results/COMPARISON.md) for per-case timings,
uncertainty, allocation counts and rejected experiments, and
[the environment](results/environment.md) for the exact validation tools.

The tests and benchmark sources were written before the production changes;
additional edge cases were added during review. Baseline execution became
possible later, using a source snapshot of `e4e7a78a` with the same tests and
benchmark harness. The baseline passed 20 of the 25 new tests and failed exactly
the four preparation-count assertions and the alternating-schema regression.
After review follow-up, the candidate passes all 462 tests (453 core, 3 Cats,
6 Kafka), including 31 codec regression tests under `com.sksamuel.avro4s.codecs`.
The six additional tests cover serialization before/after first use, exclusion
of non-serializable prepared state, lazy preparation after restoration, and
retry after a preparation failure. Before making the caches transient, the
two prepared-state serialization tests failed with `NotSerializableException`;
they now pass.

## Changes retained

| Change | Performance evidence | Correctness evidence |
| --- | --- | --- |
| Lazily prepare `ToRecord` / `FromRecord` codecs once per wrapper | `CodecPreparationBenchmarks`, with already-prepared references | Preparation counts, per-value execution, lazy first use, schema isolation, concurrent first use |
| Avoid copying fresh record field arrays (ArraySeq for encoding; Magnolia array overload for decoding) | Flat, wide and nested `RecordCodecBenchmarks`; allocation profiler | Independent encoded outputs, eager primitive reads, empty records, annotations, runtime schema ordering and custom codecs |
| Keep the array produced by `Array.map` instead of also building a List | `CollectionCodecBenchmarks.arrayEncode`, sizes 0/1/8/128/1024 | Ordering, duplicates, custom codecs, nulls, immutable Java view and input snapshots |
| Decode Java maps directly into one Scala map builder | String and Utf8 `MapCodecBenchmarks` | Both key representations, Unicode keys, custom value codecs and input snapshots |
| Check writer-schema identity on every decoded record | Required for safe reuse, measured with record/wrapper/binary decoding | Alternating field orders and missing writer fields after an initial full record |

The explicit wrapping sites receive freshly allocated arrays that the library
never mutates again. Record decoding passes its fresh array directly to
Magnolia's ProductCaseClass implementation, avoiding a sequence wrapper and the
Seq overload's conversion back to an array. The resolved Scala runtime copies
elements into TupleN, or clones the array for TupleXXL; see the bytecode check
in [environment.md](results/environment.md). No caller-owned array is wrapped. Encoded collections remain read-only
Java lists. List, Vector, Seq, Set, map-encoder and collection-decoder
implementations retain their original behavior, including Set collision semantics.

The wrapper cache changes preparation frequency, not value processing. Custom
codecs must return reusable functions; the encoder API already documents this
contract. Preparation is still lazy. The cache is transient, so deserialized
wrappers prepare again on first use instead of serializing the cached function
and any process-local state it captures. This is not a promise of byte-for-byte
or cross-version Java serialization compatibility. The shared wrapper safely initializes its
function once; it does not make an arbitrary custom stateful function thread-safe.
Schemas are assumed stable after preparation, as for directly prepared codecs.

A cached decoder must not remember the first writer schema's layout. The old
`SchemaFieldDecoder.fast` flag did that and could return swapped values. The
per-record identity check preserves positional access for the matching schema
and selects the existing safe field lookup otherwise.

Java maps should have distinct Avro string keys. Unequal keys with identical
`toString` values have ambiguous collision semantics and are not performance
fixtures.

## Experiments not retained

Iterator-based collection decoders and indexed-sequence encoding regressed some
representative inputs. Those changes were reverted. A generic hand-written array
loop was also slower at a mid-size input; the retained implementation uses
Scala's existing `Array.map`, which specializes primitive-array access.
Map presizing showed larger-map gains, but the eight-entry allocation measurements
were unstable across forks. Restricting presizing to larger maps did not resolve
that uncertainty, so map encoding was reverted entirely. The unchanged final
control also reproduced the allocation variation: it is not established that
presizing caused it. This proposal needs more investigation before adoption.
The comparison report preserves the rejected runs rather than hiding them.

Scala 3 macro specialization is not part of this patch. The two
`*DirectReference` benchmarks are hand-written, fixed-schema experiments using
the same child codecs. They retain the baseline encoding representation and do
not implement runtime-schema handling. Their results cannot establish that a
general macro preserves annotations, defaults, recursion or custom codecs.
These measured allocation/preparation changes do not require a new macro or a
Scala upgrade. JDK upgrades need a separate controlled experiment; no JDK
performance claim is made here.

## Benchmark harness

The pinned sbt-jmh 0.4.7 plugin supplies a consistent JMH 1.37 runtime and
generators. Redundant manual JMH overrides and unused `sbt-jmh-extras` were
removed from the benchmark project. The same build fix is applied to the
baseline; production dependencies are unchanged.

There are 27 benchmark methods and 79 parameterized cases. Every fixture checks
its values in trial setup, and each benchmark returns its result to JMH. The
baseline and first exploratory candidate measured all 79 cases. After addressing
the review, `candidate-reviewed.json` measures all 44 retained-scope cases in one
run. It excludes the 35 collection-decoder cases whose proposed changes were
reverted. Unchanged List, Vector and map encoders, prepared and fixed-schema
references, and binary encode/decode checks are included. Historical candidate
runs remain separate evidence of the rejected experiments.

Reported runs use JMH average time in ns/op, one thread, two forks, three 500 ms
warmups and five 500 ms measurements, with a 512 MiB heap and `-prof gc`. These
CLI flags override the longer annotation defaults. Compare normalized allocation
in B/op, not allocation rate in MB/s. Treat overlapping timing intervals as
inconclusive. Avoid concurrent builds or benchmarks during measurement.

## Reproduce

Run from the candidate repository root. Export the original production code and
copy the shared tests, benchmarks and benchmark build fix into the baseline:

```sh
task_repo="$PWD"
baseline_dir="$(mktemp -d "${TMPDIR:-/tmp}/avro4s-codec-baseline.XXXXXX")"
git archive e4e7a78a | tar -x -C "$baseline_dir"
cp -R "$task_repo/avro4s-core/src/test/scala/com/sksamuel/avro4s/codecs" \
  "$baseline_dir/avro4s-core/src/test/scala/com/sksamuel/avro4s/"
cp -R "$task_repo/benchmarks/src/main/scala/benchmarks/performance" \
  "$baseline_dir/benchmarks/src/main/scala/benchmarks/"
cp "$task_repo/build.sbt" "$baseline_dir/build.sbt"
cp "$task_repo/project/Build.scala" "$baseline_dir/project/Build.scala"
cd "$baseline_dir"
nix develop --command sbt 'avro4s-core/testOnly com.sksamuel.avro4s.codecs.*'
```

The original 25-test suite had five expected baseline failures. The expanded
31-test suite has nine: the original five plus four caching assertions after
serialization/restoration or a successful preparation retry. This was observed
as 22 passing and nine failing tests on the original production source. Inspect
the failure details before continuing. Compilation errors or other failures are not expected. Compile and
smoke-test the fixtures, then measure the baseline:

```sh
nix develop --command sbt 'benchmarks/Jmh/compile'
nix develop --command sbt 'benchmarks/Jmh/run -wi 1 -i 1 -w 100ms -r 100ms -f 1 -foe true benchmarks.performance.*'
mkdir -p benchmarks/results
nix develop --command sbt 'benchmarks/Jmh/run -wi 3 -w 500ms -i 5 -r 500ms -f 2 -prof gc -foe true -rf json -rff results/baseline.json benchmarks.performance.*'
```

JMH resolves relative output paths from the `benchmarks` subproject, so use
`results/...` or an absolute path. Preserve the baseline JSON without overwriting
the recorded evidence. Return to the candidate, run the full suite, compile and
measure the retained scope:

```sh
cd "$task_repo"
nix develop --command sbt test 'benchmarks/Jmh/compile'
nix develop --command sbt 'benchmarks/Jmh/run -wi 3 -w 500ms -i 5 -r 500ms -f 2 -prof gc -foe true -rf json -rff results/reproduced-candidate.json -e .*CollectionCodecBenchmarks.*To.* benchmarks.performance.*'
```

Use the same machine and exact JDK build for both revisions. The recorded runs
use Nix-store Zulu JDK 21.0.11+10; the reviewer reported that this flake's
`nix develop` supplied Zulu JDK 21.0.8. Check `java -version` in the environment
used for each run. A new comparison on 21.0.8 must rerun both baseline and
candidate; do not compare its candidate directly with the recorded 21.0.11 data. This session used the installed
Nix JDK/sbt packages and cached dependencies because `nix develop` could not
access the sandboxed Nix cache/daemon. The exact successful invocation is recorded
in [environment.md](results/environment.md); no permissions or host dependencies
were changed.


## Review follow-up

The changes in `LOCAL_REVIEW_FEEDBACK.md` were addressed as follows:

| Suggestion | Resolution |
| --- | --- |
| Magnolia array overload | Use `ctx.rawConstruct(values)`. The base implementation wraps an ArraySeq, but the derived ProductCaseClass overrides it and avoids the Seq overload's array copy. The redundant import is removed; the fresh benchmarks show lower allocation. |
| Map builder size hint | Remove it. The actual resolved Scala library is 2.13.16; its MapBuilderImpl and HashMapBuilder delegate to the empty Builder.sizeHint implementation. |
| Transient wrapper caches | Added, with four serialization tests and two preparation-retry tests. No exact serialized-form compatibility claim is made. |
| Empty-array branch | Retained for its measured allocation benefit; a comment explains the empty array/wrapper allocations it avoids. |
| Correctness test location | Renamed the package/directory to `codecs`. Benchmark classes remain under `benchmarks.performance`. The existing SchemaEvolutionTest is commented out; the added tests provide live alternating-schema/default coverage. |
| Primitive record snapshot test | Renamed to describe eager primitive reads. It is not cited as proof of array ownership; that rests on source ownership review and independent encoded-output tests. |
| Exploratory results size | All four historical JSON runs are losslessly gzip-compressed, preserving all measurements. Baseline and current-candidate JSON remain uncompressed. |
| JDK reproduction mismatch | Documented above, with the exact measured JDK retained for the review follow-up. |
| Pre-existing unreachable branches | Left unchanged, as the review explicitly places them outside this patch. |

Read compressed historical JSON with, for example:

```sh
gzip -dc benchmarks/results/candidate-initial.json.gz > /tmp/avro4s-candidate-initial.json
```

The earlier source manifest is retained as `results/candidate-before-review.sha256`.
It describes the pre-review snapshot, including the old test paths, and must not
be used to check the revised working tree. `results/candidate.sha256` describes
the revised candidate. `results/candidate-reviewed-measured.sha256` identifies
the exact benchmark source snapshot; only the decoder comment was clarified
afterward, with unchanged executable bytecode verified after recompilation.
The [comment patch](results/candidate-reviewed-comment.patch) records that exact
measured-to-final edit; reversing it reconstructs the measured source hash.

Round two approved the implementation with no blockers. Its optional provenance
and evidence-size suggestions are now addressed above. The Scala tuple ownership
path was verified in the resolved runtime bytecode, and the comparison report
now emphasizes the allocation reduction for `decodeWide`, whose timing interval
is broad. No production, build, test or benchmark sources changed in this second
follow-up; the existing 462 passing tests and 44-case measurement still apply.
