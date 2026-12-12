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
in a [reverse-order repeat](RECHECK.md). The first timing has a wide interval
on repeat and the second is below two nanoseconds. Neither is a confirmed
slowdown or a reason to discard the original observation.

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

Use the [benchmark driver and measurement shell from #38](https://github.com/natural-transformation/avro4s/tree/b4d5ec987a915f3e764c0ded98b9047b284fc899)
with both measured commits in local Git history. From that checkout, set
`work` to a new scratch directory. The driver exports the sources, builds
with Nix-managed sbt, and removes only candidate-only benchmark methods from
the baseline fixtures. Use a separate machine or reserved time for timing claims.

```sh
work="$(mktemp -d)"
nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" prepare
nix develop .#benchmark25 --command python3 benchmarks/post_merge.py "$work" after --name jdk25 --pattern 'benchmarks.performance.(KafkaSerdeBenchmarks.*|BinaryStreamBenchmarks.*|DataStreamBenchmarks.*|DomainCodecBenchmarks.(decodeOrder|encodeOrder))$'
nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" before
nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" after
for side in after before; do
  nix develop .#java21 --command python3 benchmarks/post_merge.py "$work" "$side" --name "$side-repeat" --pattern 'benchmarks.performance.(MessageFileBenchmarks.write|ScalarTypeCodecBenchmarks.localTimeEncode)$'
done
```

The five compressed JSON files here are the original results, including the
per-fork data and error estimates. Run `nix develop .#java21 --command python3 benchmarks/results/merged-2026-12/compare.py`
from this results checkout to regenerate all three tables.
