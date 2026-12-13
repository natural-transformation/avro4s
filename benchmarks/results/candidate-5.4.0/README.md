# 5.4.0 candidate compared with 5.3.0

This preview compares the [5.3.0 source tag](https://github.com/natural-transformation/avro4s/tree/v5.3.0)
with a local merge of [#42](https://github.com/natural-transformation/avro4s/pull/42)
and [#43](https://github.com/natural-transformation/avro4s/pull/43) on
`5df7b5e9`. The two proposed fixes target separate encoder and decoder
paths. The comparison measures the cumulative changes since 5.3.0.
The `Order` and tiny-message workloads do not exercise either bug directly.

The candidate Git tree was `adbe0c73b9bf7c698d26c8f0a848ddeaf5f508df`.
The reproduction commands use the exact two commits. Rerun against the
release commit if the library sources, build or benchmark fixtures change.

All ten workloads allocated less in both run orders. Nine allocated at
least 53% less, including 94% less for Kafka serialization and 92% less
for deserialization of an `Order`. Writing a tiny message saved 168 bytes
(5.7%). Its time fell 11% in the first comparison but only 2.2% when the
order was reversed. Treat that timing difference as inconclusive.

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
pair were 67.4% (baseline) and 78.1% (candidate). The reverse pair was
better matched at 72.9% (candidate) and 73.3% (baseline). Samples across
the four runs varied from 53.6% to 84.8%. Timings are observations on this
machine. The reproduction commands leave machine scheduling to the operator.

## Baseline first

| Workload | 5.3.0 B/op | Candidate B/op | Allocation | 5.3.0 ns/op | Candidate ns/op | Time |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| BinaryStreamBenchmarks.readBatch | 516,973.9 | 166,360.7 | -67.8% | 85,604.9 | 48,192.9 | -43.7% |
| BinaryStreamBenchmarks.writeBatch | 215,552.9 | 7,168.4 | -96.7% | 63,881.5 | 31,208.2 | -51.1% |
| BinaryStreamBenchmarks.readSingle | 34,552.1 | 7,560.0 | -78.1% | 4,889.1 | 2,132.4 | -56.4% |
| BinaryStreamBenchmarks.writeSingle | 36,672.1 | 7,288.0 | -80.1% | 5,435.9 | 1,441.0 | -73.5% |
| DataStreamBenchmarks.readBatchGivenSchema | 629,694.5 | 279,036.9 | -55.7% | 109,575.4 | 69,176.3 | -36.9% |
| DataStreamBenchmarks.writeBatch | 433,745.5 | 201,832.8 | -53.5% | 88,364.3 | 38,971.7 | -55.9% |
| KafkaSerdeBenchmarks.serialize | 24,872.1 | 1,504.0 | -94.0% | 3,632.3 | 473.6 | -87.0% |
| KafkaSerdeBenchmarks.deserialize | 34,504.1 | 2,728.0 | -92.1% | 4,936.1 | 822.7 | -83.3% |
| MessageStreamBenchmarks.readTiny | 10,008.0 | 672.0 | -93.3% | 541.1 | 120.1 | -77.8% |
| MessageStreamBenchmarks.writeTiny | 2,944.0 | 2,776.0 | -5.7% | 236.5 | 210.4 | -11.0% |

## Candidate first

| Workload | 5.3.0 B/op | Candidate B/op | Allocation | 5.3.0 ns/op | Candidate ns/op | Time |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| BinaryStreamBenchmarks.readBatch | 517,961.9 | 166,360.6 | -67.9% | 85,672.8 | 46,702.2 | -45.5% |
| BinaryStreamBenchmarks.writeBatch | 212,480.9 | 7,168.4 | -96.6% | 62,599.9 | 30,618.6 | -51.1% |
| BinaryStreamBenchmarks.readSingle | 34,492.1 | 7,480.0 | -78.3% | 5,117.4 | 2,108.8 | -58.8% |
| BinaryStreamBenchmarks.writeSingle | 36,624.1 | 7,288.0 | -80.1% | 5,410.8 | 1,452.9 | -73.1% |
| DataStreamBenchmarks.readBatchGivenSchema | 632,954.5 | 278,913.0 | -55.9% | 109,930.8 | 72,089.6 | -34.4% |
| DataStreamBenchmarks.writeBatch | 430,597.5 | 201,764.8 | -53.1% | 87,710.1 | 39,820.3 | -54.6% |
| KafkaSerdeBenchmarks.serialize | 24,908.1 | 1,504.0 | -94.0% | 3,654.1 | 497.4 | -86.4% |
| KafkaSerdeBenchmarks.deserialize | 34,504.1 | 2,728.0 | -92.1% | 4,841.0 | 826.1 | -82.9% |
| MessageStreamBenchmarks.readTiny | 10,008.0 | 672.0 | -93.3% | 531.9 | 122.5 | -77.0% |
| MessageStreamBenchmarks.writeTiny | 2,944.0 | 2,776.0 | -5.7% | 234.1 | 229.0 | -2.2% |

## Reproduce the comparison

Run from the repository root with `v5.3.0` and both review commits in
local history. The scratch directory must be new. For a final check after
merge, replace the `candidate` assignment with `candidate=$(git rev-parse HEAD)`
on the release commit. Keep other builds and benchmarks stopped during timing.

```sh
work=$(mktemp -d)
candidate=$(git merge-tree --write-tree 1de7223c6eebd69fe9fca4e664986998724d9572 1a633ddc1f711b30adad9d15f51b37638eb2c9f3)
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
