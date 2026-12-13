# 5.4.0 candidate compared with 5.3.0

This preview compares the [5.3.0 source tag](https://github.com/natural-transformation/avro4s/tree/v5.3.0)
with [the corrected #43 commit](https://github.com/natural-transformation/avro4s/commit/3ac1498796c0df64e56805cf8c4a7ad70f259f51)
on `master` through [#42](https://github.com/natural-transformation/avro4s/pull/42)
(`71053b77`). The results measure the cumulative changes since 5.3.0.
The `Order` and tiny-message workloads do not exercise either bug directly.

The measured candidate Git tree was `3e1e211afb78dbe4960c7a82f81bf09aec12eed9`.
Check the merged tree before release. If the library, build or benchmark
fixtures differ, repeat the comparison against the merged commit.

All ten workloads allocated less in both run orders. Nine allocated at
least 53% less, including 94% less for Kafka serialization and 92% less
for deserialization of an `Order`. Writing a tiny message saved 168–176
bytes (5.7–6.0%). Its time fell 4.2% in the first comparison and 14.7%
when the order was reversed. Background load varied, so the size of that
timing improvement remains uncertain.

## Method and limitations

Both versions ran on the same Apple M4 Max (16 cores, macOS 27.2.1) with
the repository's Nix-managed Temurin 21.0.13, Scala 3.3.9, Avro 1.12.2
and JMH 1.37. Each case used one worker, two forks, a fixed 512 MiB heap,
three warmups and five measured iterations of 500 ms per fork. The GC
profiler reports allocation per operation. It does not measure retained heap.

The 5.3.0 export uses the candidate's four public API fixture files,
`build.sbt` for the benchmark module's Kafka dependency, and `.jvmopts`
for the compiler heap. The published modules' source files come from
5.3.0. The comparison excludes the embedded-schema data-file reader
because the [older reader retained schemas](../allocation-2026-12/README.md#how-far-to-trust-the-numbers)
and slowed down over the course of a run. The explicit-schema reader
uses a stable schema on both versions.

Each batch operation processes 64 orders. Each single-record or Kafka
operation processes one order. The tiny cases open a binary stream for
a single long, string and boolean record.

The workstation was shared. Local builds were stopped, and each run waited
for two consecutive samples of at least 80% CPU idle. During the runs,
`top` sampled CPU idle roughly every ten seconds. The means for the first
pair were 51.3% (baseline) and 54.4% (candidate). The reverse pair averaged
68.5% (candidate) and 71.6% (baseline). Samples across the four runs varied
from 11.3% to 81.5%. The timings describe this machine under variable load.
Use a reserved host for finer timing comparisons. The reproduction commands
leave machine scheduling to the operator.

## Baseline first

| Workload | 5.3.0 B/op | Candidate B/op | Allocation | 5.3.0 ns/op | Candidate ns/op | Time |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| BinaryStreamBenchmarks.readBatch | 516,937.9 | 166,360.6 | -67.8% | 85,055.8 | 45,488.2 | -46.5% |
| BinaryStreamBenchmarks.writeBatch | 211,712.9 | 7,168.4 | -96.6% | 62,494.6 | 31,328.2 | -49.9% |
| BinaryStreamBenchmarks.readSingle | 34,276.1 | 7,464.0 | -78.2% | 4,759.8 | 2,062.4 | -56.7% |
| BinaryStreamBenchmarks.writeSingle | 36,640.1 | 7,336.0 | -80.0% | 5,491.1 | 1,502.8 | -72.6% |
| DataStreamBenchmarks.readBatchGivenSchema | 632,258.7 | 278,925.0 | -55.9% | 117,579.8 | 74,370.2 | -36.7% |
| DataStreamBenchmarks.writeBatch | 436,909.6 | 200,120.9 | -54.2% | 94,435.1 | 41,013.5 | -56.6% |
| KafkaSerdeBenchmarks.serialize | 25,040.1 | 1,504.0 | -94.0% | 3,694.6 | 527.0 | -85.7% |
| KafkaSerdeBenchmarks.deserialize | 34,456.1 | 2,728.0 | -92.1% | 5,070.8 | 884.2 | -82.6% |
| MessageStreamBenchmarks.readTiny | 10,008.0 | 672.0 | -93.3% | 542.7 | 122.7 | -77.4% |
| MessageStreamBenchmarks.writeTiny | 2,944.0 | 2,776.0 | -5.7% | 235.6 | 225.6 | -4.2% |

## Candidate first

| Workload | 5.3.0 B/op | Candidate B/op | Allocation | 5.3.0 ns/op | Candidate ns/op | Time |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| BinaryStreamBenchmarks.readBatch | 524,106.1 | 166,324.7 | -68.3% | 87,935.8 | 48,820.1 | -44.5% |
| BinaryStreamBenchmarks.writeBatch | 214,784.9 | 7,168.4 | -96.7% | 63,186.0 | 32,224.5 | -49.0% |
| BinaryStreamBenchmarks.readSingle | 34,372.1 | 7,516.0 | -78.1% | 4,652.4 | 2,147.8 | -53.8% |
| BinaryStreamBenchmarks.writeSingle | 36,648.1 | 7,288.0 | -80.1% | 5,403.5 | 1,447.0 | -73.2% |
| DataStreamBenchmarks.readBatchGivenSchema | 634,490.6 | 278,737.0 | -56.1% | 109,269.2 | 70,008.4 | -35.9% |
| DataStreamBenchmarks.writeBatch | 430,669.5 | 201,748.8 | -53.2% | 87,375.4 | 38,989.8 | -55.4% |
| KafkaSerdeBenchmarks.serialize | 25,208.1 | 1,504.0 | -94.0% | 3,654.9 | 489.5 | -86.6% |
| KafkaSerdeBenchmarks.deserialize | 34,504.1 | 2,728.0 | -92.1% | 4,904.8 | 829.3 | -83.1% |
| MessageStreamBenchmarks.readTiny | 10,008.0 | 672.0 | -93.3% | 487.3 | 145.2 | -70.2% |
| MessageStreamBenchmarks.writeTiny | 2,952.0 | 2,776.0 | -6.0% | 253.6 | 216.2 | -14.7% |

## Reproduce the comparison

Run from the repository root with `v5.3.0` and the reviewed #43
commit in local history. Use a new scratch directory. After #43 merges,
check the merge tree with `git rev-parse 'origin/master^{tree}'` and use
`candidate=$(git rev-parse origin/master)` to measure the merged revision.
Keep other builds and benchmarks stopped during timing.

```sh
work=$(mktemp -d)
candidate=3ac1498796c0df64e56805cf8c4a7ad70f259f51
nix develop .#java21 --command python3 -B - "$work" "$candidate" <<'PY'
from pathlib import Path
import subprocess, sys
sys.path.insert(0, "benchmarks")
from post_merge import export, PERF
work = Path(sys.argv[1]).resolve()
candidate = sys.argv[2]
for label, ref in [("before", "v5.3.0"), ("after", candidate)]:
    dest = work / label
    dest.mkdir()
    export(ref, dest)
    if label == "before":
        export(candidate, dest, "build.sbt", ".jvmopts", *(str(PERF / f) for f in (
            "CodecBenchmarkParams.scala", "DomainFixtures.scala", "StreamBenchmarks.scala", "MessageSizeBenchmarks.scala")))
    subprocess.run(["sbt", "-batch", "-Dsbt.server.autostart=false",
                    "benchmarks/Jmh/compile", "export benchmarks/Jmh/fullClasspath"], cwd=dest, check=True)
PY
pattern='benchmarks\.performance\.(KafkaSerdeBenchmarks\..*|BinaryStreamBenchmarks\..*|DataStreamBenchmarks\.(writeBatch|readBatchGivenSchema)|MessageStreamBenchmarks\..*)$'
for side in before after; do
  nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" "$side" --pattern "$pattern"
done
for side in after before; do
  nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" "$side" --name "$side-repeat" --pattern "$pattern"
done
nix develop .#java21 --command python3 benchmarks/results/candidate-5.4.0/compare.py "$work"
```

Omit `"$work"` from the last command to regenerate both tables from the
[baseline](before.json.gz), [candidate](after.json.gz),
[candidate repeat](after-repeat.json.gz) and [baseline repeat](before-repeat.json.gz)
files in this directory.

## Released wire fixture

The [ScalaCheck property](../../src/test/scala/benchmarks/performance/OrderStreamProperties.scala)
mixes the 314-byte [5.3.0 message](../../src/test/resources/avro4s-5.3.0/order.bin)
with generated messages. It checks both binary streams and the Kafka serde.
The test uses the same `Order` as the benchmarks. The original 5.3.0 writer and
reader were also checked independently in a scratch build against the
published library.

To regenerate the fixture, run the following from the repository root.

```sh
fixture=$(mktemp -d)
sources="$fixture/src/main/scala"
mkdir -p "$fixture/project" "$sources"
cp project/build.properties "$fixture/project/"
cp benchmarks/src/main/scala/benchmarks/performance/DomainFixtures.scala "$sources/"
cp benchmarks/src/test/resources/avro4s-5.3.0/CaptureOrder.scala.txt "$sources/CaptureOrder.scala"
cat > "$fixture/build.sbt" <<'SBT'
scalaVersion := "3.3.9"
scalacOptions += "-Yretain-trees"
libraryDependencies += "com.natural-transformation" %% "avro4s-kafka" % "5.3.0"
SBT
nix develop .#java21 --command bash -ec 'cd "$1" && sbt -batch -Dsbt.server.autostart=false run' bash "$fixture"
cmp "$fixture/order.bin" benchmarks/src/test/resources/avro4s-5.3.0/order.bin
```
