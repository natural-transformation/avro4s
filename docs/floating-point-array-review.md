# Code review guide for binary float and double arrays

The main question is whether avro4s can copy primitive arrays in bulk while
producing exactly the bytes and values that Avro would produce. Start with
the [regression tests](../avro4s-core/src/test/scala/com/sksamuel/avro4s/codecs/FloatingPointArrayTest.scala),
then follow one array through the writer and reader. Commit `d396efc7`
introduced the optimized codecs, `d518549c` addressed the first review and
`22013491` adjusted spare capacity and added boundary coverage.

## Trace a record across the boundaries

Use the `Frame` test in `FloatingPointArrayTest`.
Its 600-byte prefix, 1,025 floats, 32 doubles and trailing integer expose
offset mistakes that a single array at the start of a stream can hide.

1. **Check eligibility.** Inspect the array [`directWriter`](../avro4s-core/src/main/scala/com/sksamuel/avro4s/encoders/collections.scala)
   and [`ArrayDecoder.directReader`](../avro4s-core/src/main/scala/com/sksamuel/avro4s/decoders/collections.scala).
   Verify the primitive `ClassTag` and element schema before each cast.
   Java serialization copies codec instances. The writer checks the built-in
   boxing function and the reader checks the exact decoder class. Both
   float and double tests use a custom function with the standard branch
   type. Check that the transformation still runs.
2. **Check framing and ownership.** The [array writers](../avro4s-core/src/main/scala/com/sksamuel/avro4s/encoders/DirectCollections.scala)
   use bulk writes only with `ScratchEncoder` and at least eight elements.
   In [`reserveArrayBlock`](../avro4s-core/src/main/scala/com/sksamuel/avro4s/ScratchEncoder.scala),
   verify the size calculation stays in `Long` through the capacity check.
   The little-endian view must cover exactly 4,100 payload bytes for the
   floats. The count, final zero and space reserved for trailing fields
   must lie outside the typed view. When null weights cause the second
   write to fail, the first and third records must remain intact.
   In the exact-fit test, the count and payload fill the buffer. The writer
   must reserve the final zero before creating the view, or the view can
   point at the old buffer after growth.
3. **Check both input paths.** In [`FloatingPointArrays.read`](../avro4s-core/src/main/scala/com/sksamuel/avro4s/decoders/DirectCollections.scala),
   a known length lets the plain binary decoder fill the first block in
   place after `checkBlock` verifies the byte count. The last float lands
   at index 1,024. For unknown lengths, the builder must save the first
   chunk before reusing it. Check the truncated input claiming ten million
   floats and the block that grows from 20 to 60 items. A validating
   decoder must see each item.
4. **Check other collections.** [`readBlocks` and `readElements`](../avro4s-core/src/main/scala/com/sksamuel/avro4s/decoders/DirectCollections.scala)
   also serve existing collection readers. Check every block count, including
   later blocks, and the allocation scope on exceptional exits. After a
   conversion failure the reader must consume the remaining items without
   calling the failing conversion again, then surface the original failure.

Treat changed wire bytes, lost NaN payloads or signed zeros, skipped custom
codecs, and reads that consume the next field as correctness blockers.
The mixed-block tests check every truncated prefix with array-backed
and stream-backed input.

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
| Binary round trips of 64 records | The initial bounded version reached 4.03×–8.44× baseline throughput at 128, 1,024 or 4,096 elements. |
| Eight elements and the mixed `Order` control | Small arrays fell short of 2× in most comparisons. The control changed by about 5% or less. |
| Kafka messages with 1,024 floats | The first baseline was slow for both operations. The repeat measured 10.81× for writes and 7.75× for reads. |
| Review changes | Compare the [three spare capacity settings](../benchmarks/results/floating-point-arrays/README.md#space-for-trailing-fields) with the array last and with two trailing fields. Check serialization before and after the first message. |
| Single-message latency | The reviewer ran the [JMH fixture](../benchmarks/src/main/scala/benchmarks/performance/FloatingPointArrayBenchmarks.scala) separately. The archived results measure batches. |

## Verify from the repository root

```sh
git diff 2cbc6461 22013491 -- avro4s-core/src/main
nix develop .#java21 --command sbt 'avro4s-core/testOnly com.sksamuel.avro4s.codecs.FloatingPointArrayTest'
nix develop .#java21 --command sbt test 'benchmarks/test' 'benchmarks/Jmh/compile'
nix develop .#java21 --command python3 scripts/verify-java-target.py
nix develop .#java21 --command python3 benchmarks/results/floating-point-arrays/compare.py
```

The last command checks the archived runs and prints 24 exploratory rows,
27 confirmation rows, 24 review rows and 15 spare capacity rows. For fresh timings, follow the
[reproduction instructions](../benchmarks/results/floating-point-arrays/README.md#reproduce)
on a quiet host.
