# 5.4.0 candidate compared with 5.3.0

This comparison uses the [5.3.0 source tag](https://github.com/natural-transformation/avro4s/tree/v5.3.0)
and [`master` after merging #43](https://github.com/natural-transformation/avro4s/commit/5298616c841a29d34195a08a007eec8055531f3b)
(`5298616c`, tree `3e1e211afb78dbe4960c7a82f81bf09aec12eed9`).
The results measure the cumulative changes since 5.3.0. The `Order` and
tiny-message workloads do not isolate the changes in #42 or #43.

All ten workloads allocated less in both run orders. Nine allocated at
least 53% less, including 94% less for Kafka serialization and 92% less
for deserialization of an `Order`. Writing a tiny message saved 168 bytes
(5.7%). Its time fell 7.8% in the first comparison and 4.9% in the repeat.
Background load varied, so small timing differences remain inconclusive.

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
pair were 67.7% (baseline) and 71.2% (candidate). The reverse pair averaged
64.0% (candidate) and 77.6% (baseline). Samples across the four runs varied
from 31.3% to 84.9%. The timings describe this machine under variable load.
Use a reserved host for finer timing comparisons. The reproduction commands
leave machine scheduling to the operator.

## Baseline first

| Workload | 5.3.0 B/op | Candidate B/op | Allocation | 5.3.0 ns/op | Candidate ns/op | Time |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| BinaryStreamBenchmarks.readBatch | 517,029.9 | 166,360.7 | -67.8% | 87,675.6 | 47,879.7 | -45.4% |
| BinaryStreamBenchmarks.writeBatch | 214,784.9 | 7,168.4 | -96.7% | 63,655.3 | 29,920.3 | -53.0% |
| BinaryStreamBenchmarks.readSingle | 34,276.1 | 7,472.0 | -78.2% | 4,614.9 | 2,117.5 | -54.1% |
| BinaryStreamBenchmarks.writeSingle | 36,608.1 | 7,264.0 | -80.2% | 5,536.9 | 1,407.7 | -74.6% |
| DataStreamBenchmarks.readBatchGivenSchema | 633,323.3 | 278,985.0 | -55.9% | 110,530.3 | 69,695.8 | -36.9% |
| DataStreamBenchmarks.writeBatch | 427,881.5 | 198,720.8 | -53.6% | 86,538.3 | 38,578.5 | -55.4% |
| KafkaSerdeBenchmarks.serialize | 25,280.1 | 1,504.0 | -94.1% | 3,698.3 | 483.8 | -86.9% |
| KafkaSerdeBenchmarks.deserialize | 34,472.1 | 2,728.0 | -92.1% | 4,925.8 | 857.0 | -82.6% |
| MessageStreamBenchmarks.readTiny | 10,008.0 | 672.0 | -93.3% | 500.2 | 121.2 | -75.8% |
| MessageStreamBenchmarks.writeTiny | 2,944.0 | 2,776.0 | -5.7% | 235.6 | 217.2 | -7.8% |

## Candidate first

| Workload | 5.3.0 B/op | Candidate B/op | Allocation | 5.3.0 ns/op | Candidate ns/op | Time |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| BinaryStreamBenchmarks.readBatch | 525,166.0 | 166,308.9 | -68.3% | 86,711.5 | 49,442.1 | -43.0% |
| BinaryStreamBenchmarks.writeBatch | 214,784.8 | 7,168.4 | -96.7% | 62,119.7 | 30,778.4 | -50.5% |
| BinaryStreamBenchmarks.readSingle | 34,240.1 | 7,472.0 | -78.2% | 4,472.1 | 2,144.8 | -52.0% |
| BinaryStreamBenchmarks.writeSingle | 36,600.1 | 7,264.0 | -80.2% | 5,444.2 | 1,474.8 | -72.9% |
| DataStreamBenchmarks.readBatchGivenSchema | 635,495.1 | 279,104.9 | -56.1% | 107,197.9 | 69,909.7 | -34.8% |
| DataStreamBenchmarks.writeBatch | 434,089.4 | 198,784.8 | -54.2% | 86,529.6 | 38,971.8 | -55.0% |
| KafkaSerdeBenchmarks.serialize | 25,364.1 | 1,504.0 | -94.1% | 3,792.3 | 491.2 | -87.0% |
| KafkaSerdeBenchmarks.deserialize | 34,440.1 | 2,728.0 | -92.1% | 5,013.9 | 839.2 | -83.3% |
| MessageStreamBenchmarks.readTiny | 10,008.0 | 672.0 | -93.3% | 534.9 | 123.6 | -76.9% |
| MessageStreamBenchmarks.writeTiny | 2,944.0 | 2,776.0 | -5.7% | 235.9 | 224.3 | -4.9% |

## Reproduce the comparison

Run from the repository root with `v5.3.0` and the merge commit in local
history. Use a new scratch directory. Keep other builds and benchmarks
stopped during timing. Repeat the comparison if the library sources, build
or benchmark fixtures change.

```sh
work=$(mktemp -d)
candidate=5298616c841a29d34195a08a007eec8055531f3b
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
