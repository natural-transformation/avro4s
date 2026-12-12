# Codec experiments after the direct reader and writer merge

These are local observations on an Apple Silicon workstation with the
repository's Nix-managed Temurin 21.0.13. The machine was shared. Allocation
counts are more reproducible than the timings. All new fixtures check their
results outside the measured operation.

## Write UUIDs into the stream buffer

The original stream formatted a UUID into a new 36-byte array and copied it
to the scratch buffer. The revised writer reserves that space and fills it
directly. It keeps the string length check. Generic encoders and external
Avro encoders still receive an independent byte array.

| Version | ns/op | B/op |
| --- | ---: | ---: |
| Before (`0c6c0443` with the fixture) | 21.69 | 56 |
| In-place, digit loop | 26.18 | <0.01 |
| In-place, pair lookup | 25.96 | <0.01 |
| In-place, groups of four digits | 18.97 | <0.01 |

Keep the last variant. The first two saved memory but increased CPU time.
The offset tests include growth, leading bytes and a following field. The
limit tests cover the 36-byte boundary and failure behavior.

## Specialization experiment

`PrimitiveWriter` is a benchmark-only Scala 3 macro. It emits unboxed field
reads and writes in declaration order. The trial verifies binary equivalence
with the prepared derived codec, including extreme integers and negative zero.

| Fixture | Derived ns/op | Macro ns/op | Derived B/op | Macro B/op |
| --- | ---: | ---: | ---: | ---: |
| Four mixed primitive fields | 31.07 | 11.60 | 64 | <0.01 |
| Twelve longs | 47.84 | 24.28 | 288 | <0.01 |

Keep this as a reference. A production writer would need to prove that
the runtime schema, field order, annotations, custom codecs and serialization
semantics match. The cost of selecting and preparing such a writer is absent
here. No public codec or derivation behavior depends on this experiment.

## Shared objects and legacy fixtures

`ReferenceGraphBenchmarks` compares a record with two references to one child
against the same data in two distinct instances. Both encoded to the same
bytes and allocated 416 B/op in a short one-fork check. This measures repeated
references, not cyclic graphs. Avro serializes each occurrence.

The legacy Encoding and Decoding fixtures now use JDK defaults with the same
512 MiB heap as the other benchmarks. Only these forks allow Avro to load the
four checked-in Java fixture classes. This replaces a removed JVM option and
avoids broad changes to application settings. The legacy throughput numbers
from the old JVM configuration cannot be compared directly.

## Reproduce

The UUID and primitive writer comparisons used two forks, three warmups and
four measurements of 300 ms with JMH's GC profiler.

```sh
nix develop .#java21 --command sbt 'benchmarks/Jmh/run -wi 3 -w 300ms -i 4 -r 300ms -f 2 -prof gc -foe true benchmarks.performance.UuidStreamBenchmarks.* benchmarks.performance.PrimitiveWriterBenchmarks.*'
nix develop .#java21 --command sbt 'benchmarks/Jmh/run -wi 1 -i 2 -w 200ms -r 200ms -f 1 -prof gc -foe true benchmarks.performance.ReferenceGraphBenchmarks.*'
nix develop .#java21 --command sbt 'benchmarks/Jmh/run -wi 0 -i 1 -r 100ms -f 1 -foe true benchmarks.Encoding.* benchmarks.Decoding.*'
```
