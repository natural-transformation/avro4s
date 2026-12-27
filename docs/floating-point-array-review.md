# Code review guide for binary float and double arrays

The main question is whether avro4s can copy primitive arrays in bulk while
producing exactly the bytes and values that Avro would produce. Start with
the [nine regression tests](../avro4s-core/src/test/scala/com/sksamuel/avro4s/codecs/FloatingPointArrayTest.scala),
then follow one array through the writer and reader. The codec and test
changes are in `d396efc7`, based on `2cbc6461`.

## Trace a record across the boundaries

Use the [`Frame` test](../avro4s-core/src/test/scala/com/sksamuel/avro4s/codecs/FloatingPointArrayTest.scala#L67).
Its 600-byte prefix, 1,025 floats, 32 doubles and trailing integer expose
offset mistakes that a single array at the start of a stream can hide.

1. **Check eligibility.** In [the encoder](../avro4s-core/src/main/scala/com/sksamuel/avro4s/encoders/collections.scala#L55)
   and [the decoder](../avro4s-core/src/main/scala/com/sksamuel/avro4s/decoders/collections.scala#L40),
   verify the codec identity, primitive `ClassTag` and element schema before
   each cast. A mapped codec must still transform every item. The reader
   must respect subclasses and logical conversions. Check mismatched numeric
   schemas for both accepted promotions and rejected conversions.
2. **Check framing and ownership.** The [array writers](../avro4s-core/src/main/scala/com/sksamuel/avro4s/encoders/DirectCollections.scala#L68)
   use bulk writes only with `ScratchEncoder` and at least eight elements.
   In [`reserveArrayBlock`](../avro4s-core/src/main/scala/com/sksamuel/avro4s/ScratchEncoder.scala#L164),
   verify the size calculation stays in `Long` through the capacity check.
   The little-endian view must cover exactly 4,100 payload bytes for the
   floats. The count and final zero must lie outside the view. A failed
   second write with null weights must leave the first and third records intact.
3. **Check chunk reuse.** In [`FloatingPointArrays.read`](../avro4s-core/src/main/scala/com/sksamuel/avro4s/decoders/DirectCollections.scala#L122),
   follow the first 1,024 floats into the builder before the last float
   overwrites the start of the chunk. Only one more value should be appended.
   Verify that the following doubles and integer decode correctly. Only the
   exact Avro `BinaryDecoder` may read raw bytes, and only for chunks of
   at least 16 items. Validating decoders must see each item.
4. **Check other collections.** [`readBlocks` and `readElements`](../avro4s-core/src/main/scala/com/sksamuel/avro4s/decoders/DirectCollections.scala#L83)
   also serve existing collection readers. Check every block count, including
   later blocks, and the allocation scope on exceptional exits. After a
   conversion failure the reader must consume the remaining items without
   calling the failing conversion again, then surface the original failure.

Treat changed wire bytes, lost NaN payloads or signed zeros, skipped custom
codecs, and reads that consume the next field as correctness blockers.
The [mixed-block tests](../avro4s-core/src/test/scala/com/sksamuel/avro4s/codecs/FloatingPointArrayTest.scala#L117)
also check every truncated prefix with array-backed and stream-backed input.

## Evaluate the performance claim

The [report](../benchmarks/results/floating-point-arrays/README.md) compares
typed loops, whole-block copies and the retained bounded reader. Inspect
[`BatchTrial.scala`](../benchmarks/results/floating-point-arrays/BatchTrial.scala)
for the timed work and [`compare.py`](../benchmarks/results/floating-point-arrays/compare.py)
for the per-JVM medians. Check both run orders and the allocation tradeoff.
Only the temporary read buffers are capped. The result array and the writer's
record buffer still scale with the data.

| What to check | How to interpret it |
| --- | --- |
| Binary round trips of 64 records | Throughput rose 4.03×–8.44× for arrays of 128, 1,024 or 4,096 elements. |
| Eight elements and the mixed `Order` control | Small arrays fell short of 2× in most comparisons. The control changed by about 5% or less. |
| Kafka writes with 1,024 floats | The 26.96× result had a slow baseline. The reverse-order comparison measured 10.81×. |
| Single-message latency | The [JMH fixture](../benchmarks/src/main/scala/benchmarks/performance/FloatingPointArrayBenchmarks.scala) compiled, but the shared JMH lock prevented timing. The batch trial cannot establish single-stream latency. |

## Verify from the repository root

```sh
git diff 2cbc6461...HEAD -- avro4s-core/src/main
nix develop .#java21 --command sbt 'avro4s-core/testOnly com.sksamuel.avro4s.codecs.FloatingPointArrayTest'
nix develop .#java21 --command sbt test 'benchmarks/test' 'benchmarks/Jmh/compile'
nix develop .#java21 --command python3 scripts/verify-java-target.py
nix develop .#java21 --command python3 benchmarks/results/floating-point-arrays/compare.py
```

The last command checks the archived runs and prints 24 exploratory rows
followed by 27 confirmation rows. For fresh timings, follow the
[reproduction instructions](../benchmarks/results/floating-point-arrays/README.md#reproduce)
on a quiet host. The measured candidate's `git rev-parse HEAD:avro4s-core/src/main`
is `35d4be4153a53ce8f79bd00cb4882dae315eb457`.
