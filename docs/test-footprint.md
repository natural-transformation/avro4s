# Test compilation footprint

A small test-only pass shares recurring nested SchemaFor, Encoder and Decoder
instances inside DirectDecodeCoverageTest and DirectDecodeDifferentialTest.
Each check still prepares fresh encode/decode functions. Custom-codec cases stay
local, all test inputs and assertions remain, and production code is unchanged.
No test data, coverage or collection sizes were reduced.

## Local evidence (2026-12-12)

Compared baseline `0c6c0443` with the original derivation change at
`f875bf2f` on the same host, Nix-managed Eclipse
Adoptium Java 21.0.13, Scala 3.3.9 and sbt 1.13.1. Both runs started with
`avro4s-core/clean`, compiled production separately, then compiled all 233 Scala
and 6 Java test sources. The test compile reported 72 seconds before and 53 seconds
after. The latter trial also included the subsequently reverted hash experiment
described below. These are single local observations, not a benchmark or CI guarantee.

Class-file counts and total `.class` bytes in
`avro4s-core/target/scala-3.3.9/test-classes`:

| Scope | Classes before | Classes after | Bytes before | Bytes after |
| --- | ---: | ---: | ---: | ---: |
| all | 12,942 | 12,617 | 63,928,341 | 62,420,942 |
| DirectDecodeCoverageTest | 608 | 385 | 2,670,312 | 1,544,540 |
| DirectDecodeDifferentialTest | 608 | 506 | 2,305,161 | 1,923,533 |

Counts include generated nested classes; suite rows match their names. The full
test tree was cleaned for each measurement, so deleted generated classes do not
inflate the result. Final counts were refreshed after recompiling the restored
collection test. TASTy and other non-class files are excluded.

The unchanged CollectionsAllocationTest first test took 28.291 seconds. A trial
caching its reference hash took 28.857 seconds, so that change was not retained.
The large-size runtime cost remains follow-up work; all sizes and assertions stay.

## Property tests and safeguards

The measurements above predate ScalaCheck. The property suite imports the
same derived codecs as the example suites to avoid expanding their macros
again. It checks prepared readers across successive records, collection
blocks, changed field order and truncated input. Use the original revisions
for the class-file comparison and the current branch for the test commands.

```sh
nix develop --command sbt 'avro4s-core/clean' 'avro4s-core/compile' 'avro4s-core/Test/compile'
nix develop --command sbt 'avro4s-core/testOnly *SharedDecodeProperties'
nix develop --command sbt 'avro4s-core/testOnly *DirectDecodeCoverageTest *DirectDecodeDifferentialTest *CollectionsAllocationTest -- -oD'
```

All affected suites pass. The original collection suite passed separately before
the change; no tests were removed. Keep `.jvmopts` at its existing 3 GB safety
margin: class-file reduction is not peak compiler-memory evidence, and no reduced
heap has been validated on both Java 21 and Java 25. CI should continue checking
both JDKs without timing thresholds.
