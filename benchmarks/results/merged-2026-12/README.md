# Direct codecs after the reader-cache fix

The [full comparison](CODECS.md) measures #25 against the code already
containing #26. The baseline is `c2f7f576` and the candidate is `0c6c0443`.
The 224 matched cases include the embedded-schema file reader. Both versions
have the retention fix. The candidate runs nine additional direct API cases.
The later work in #27–#39 is outside these two source snapshots.

| Operation | Baseline B/op | Candidate B/op | Time change |
| --- | ---: | ---: | ---: |
| Kafka serialize one Order | 24,968 | 1,560 | −86% |
| Kafka deserialize one Order | 33,241 | 2,728 | −80% |
| Binary write 64 records | 217,857 | 10,752 | −51% |
| Binary read 64 records | 519,941 | 166,377 | −42% |
| Data file write 64 records | 431,170 | 202,321 | −56% |
| Data file read 64 records using the file schema | 624,274 | 272,381 | −33% |

Across all matched cases, the median time change was −24.7%. Of 206 cases
that allocated at least one byte per operation, 96 allocated half or less.
These aggregates give each parameter combination equal weight.

Two timings rose by more than 10% in the main run. The file write at 1,300
bytes rose by 17% and local time encoding rose by 16%. Both changed direction
in a [reverse-order repeat](RECHECK.md). The same baseline code took 1,023 ns
per 1,300-byte write in the main run and 1,339 ns in the repeat, a 31%
difference. The repeat has a wide interval for that write, and local time
encoding took less than two nanoseconds. Neither slowdown was confirmed.

## Java comparison

The [11-case Java 21 and 25 comparison](JDK.md) uses exactly the same compiled
candidate classes, one host and Temurin 21.0.13+9 and 25.0.4.1+1. These runs
have fixed 512 MiB heaps. The median time difference was +0.3% on Java 25.
No case changed by more than 10% in either direction. This is insufficient
evidence for changing the default JDK for performance.

## Method and limitations

JMH 1.37 ran one worker, two forks, three 500 ms warmups, five 500 ms
measurements and the GC profiler on the same Apple Silicon host. The full
Java 21 baseline and candidate ran sequentially for 32m41s and 34m04s. The
Java 25 subset ran separately. The union benchmarks use the JVM's default
heap in both versions. The comparison script checks that paired JVM flags
agree and normalizes throughput benchmarks to nanoseconds per operation.

Local test builds and other benchmarks were stopped before the full runs.
The workstation stayed shared. Two consecutive 80% CPU-idle samples were
unavailable during the initial idle check. Aggregate CPU idle averaged
approximately 65% during the baseline and 60% during the candidate, sampled
every ten seconds. Treat small time differences as inconclusive. The GC
profiler's B/op is a measure of allocation, not retained heap size.

## Reproduce

Run from the repository root with both measured commits in local Git
history. The [benchmark driver](../../post_merge.py) exports both snapshots
into a new scratch directory and builds them with the Java 21 Nix shell.
It uses the same fixtures for both, excluding the nine direct API cases
from the baseline. The [`benchmark25` shell](../../../flake.nix) runs the
same compiled candidate on Temurin 25. Reserve a quiet machine for timing runs.

```sh
work="$(mktemp -d)"
nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" prepare
nix develop .#benchmark25 --command python3 benchmarks/post_merge.py "$work" after --name jdk25 --pattern 'benchmarks.performance.(KafkaSerdeBenchmarks.*|BinaryStreamBenchmarks.*|DataStreamBenchmarks.*|DomainCodecBenchmarks.(decodeOrder|encodeOrder))$'
nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" before
nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" after
for side in after before; do
  nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" "$side" --name "$side-repeat" --pattern 'benchmarks.performance.(MessageFileBenchmarks.write|ScalarTypeCodecBenchmarks.localTimeEncode)$'
done
cp benchmarks/results/merged-2026-12/compare.py "$work/"
nix develop .#java21 --command python3 "$work/compare.py"
```

The commands above write new results and tables under `$work`. The five
original compressed JSON files here include per-fork data and error estimates.
Use them to regenerate the three checked-in tables from the repository root.

```sh
nix develop .#java21 --command python3 benchmarks/results/merged-2026-12/compare.py
```
