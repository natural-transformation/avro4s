# Direct binary codecs, December 2026

What [the direct binary codecs](../../PERFORMANCE.md#direct-binary-codecs-december-2026) save. The baseline is PR 24 (`2185c39d`).
[COMPARISON.md](COMPARISON.md) has all 224 benchmarks that both versions can run.
The candidate measurements predate the review fixes described in [the performance notes](../../PERFORMANCE.md).

The typical benchmark takes 27% less time (the median). 140 of 223 are more than 10% faster. 96 of the 206 that allocate
anything worth measuring allocate half or less, and none allocates noticeably more.

| What | Baseline B/op | Now B/op | | Baseline µs/op | Now µs/op | |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Kafka serde: serialize an `Order` | 25,320 | 1,552 | -94% | 3.6 | 0.5 | -87% |
| Kafka serde: deserialize an `Order` | 32,916 | 2,728 | -92% | 4.2 | 0.8 | -80% |
| Binary stream: write 64 records | 214,785 | 10,752 | -95% | 63.9 | 30.2 | -53% |
| Binary stream: read 64 records | 515,534 | 166,377 | -68% | 86.8 | 46.8 | -46% |
| Binary stream for each record: write | 36,664 | 7,336 | -80% | 5.5 | 1.4 | -74% |
| Binary stream for each record: read | 32,892 | 7,488 | -77% | 4.2 | 2.1 | -49% |
| Data file: write 64 records | 429,308 | 203,625 | -53% | 88.3 | 39.3 | -55% |
| Data file: read 64 records, with a reader schema | 639,743 | 275,657 | -57% | 112.6 | 70.5 | -37% |
| Generic record: encode an `Order` | 3,144 | 2,520 | -20% | 0.45 | 0.38 | -16% |
| Generic record: decode an `Order` | 2,276 | 896 | -61% | 0.44 | 0.24 | -45% |
| Prepare the encoder of an `Order` | 24,040 | 4,764 | -80% | 3.2 | 1.1 | -65% |
| Derive the schema of an `Order` | 137,202 | 46,812 | -66% | 26.7 | 8.2 | -69% |

An `Order` has strings, options, an enum, a union, nested records, lists, a map, a UUID, a timestamp and decimals.

## How far to trust the numbers

- Apple M4 Max with 16 cores and 128 GB, macOS 27.2.1, Temurin 21.0.13, Scala 3.3.9, Avro 1.12.2, JMH 1.37.
- Two runs of each version, one after the other: three warmups and five measurements of 500 ms, `-prof gc`, and a heap of
  512 MB (but `UnionCodecBenchmarks` has that of the JVM).
- The machine was not idle. Two runs of the same version differ by 2% to 3% (the median), and by 6% to 9% for one benchmark in ten.
  So do not read anything into a difference below 10%. The bytes are more exact than the times.
- Two benchmarks are more than 10% slower. `MessageFileBenchmarks.write` (800 bytes) writes to a file, and took between 693 and
  917 ns in four runs. `StreamSetupBenchmarks.writeOnly` is half of an operation; encoding and writing together are not slower.
- The time of `DataStreamBenchmarks.readBatchEmbeddedSchema` is left out. In the baseline it grows from 123 to 2,249 µs during a run,
  because Avro 1.12.2 keeps 2 to 5 KB for ever for each schema that it has not seen. The direct codecs do not meet that.

`baseline-*.json.gz` and `candidate-*.json.gz` are the runs. Nine benchmarks, of `DirectReader` and `DirectWriter`, are only in the
candidate.
