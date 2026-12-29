# Binary float and double arrays

The target was twice the throughput of `2cbc6461` for complete records carrying
an array. Each record has a long ID and either an `Array[Float]` (embedding)
or an `Array[Double]` (samples). The control is the existing mixed-field
[`Order` batch](../../src/main/scala/benchmarks/performance/StreamBenchmarks.scala).

**The first bounded implementation reached 4.03× to 8.44× baseline
throughput** for binary round trips at the three larger sizes (128, 1,024
and 4,096) in both run orders. Kafka
serialization and deserialization each exceeded 3× at these sizes.
Eight-element inputs improved less. The control showed no consistent
change beyond 5%. The [review comparison](#review-comparison) covers large
reads and restored codecs. The [writer comparison](#space-for-trailing-fields)
explains the final choice of 64 spare bytes.

## What changed

The original direct writer fetched each array element through an erased type
and handed a boxed value to a numeric writer. Reading went through a generic
element reader and array builder. The new path requires the built-in codec,
the exact primitive array type and the corresponding Avro element schema.
Mapped codecs, numeric conversions, other collections and generic records
keep their existing paths. The wire format is unchanged.

* **Writes.** A scratch encoder reserves the payload and the final zero together.
  At eight or more elements a little-endian typed buffer copies the array
  into that space. When the array forces growth, the writer requests 64 extra
  bytes for trailing fields if the record limit allows it. The initial buffer
  is still 128 bytes. Smaller arrays and other Avro encoders use typed loops
  with the normal per-item calls.
* **Reads.** Only Avro's plain binary decoder reads contiguous bytes. Below
  16 elements, or with another decoder, the reader calls `readFloat` or
  `readDouble` for each value. The temporary byte buffer is local to one
  array and bounded by Avro's initial collection capacity, 1,024 elements
  in 1.12.2 (4 or 8 KiB). With a known input length, the revised reader
  fills an exactly sized first block after checking that its bytes fit.
  On unknown-length streams it grows the result as data arrives. Further
  blocks use a builder. Every block still goes through Avro's count checks
  and the existing minimum-byte check.

## Experiments

The [exploratory log](trial.csv.gz) covers all four sizes and three operations
in one JVM per version and shape. Each cell below shows median ns/record.
Allocation is in bytes/record in the same version order.

| Payload | Operation | Original | Typed loops | Whole block | Allocated bytes |
| --- | --- | ---: | ---: | ---: | ---: |
| 1,024 floats | Binary round trip | 6,046.0 | 4,013.5 | 616.4 | 41,409 / 8,639 / 12,537 |
| 1,024 doubles | Binary round trip | 7,373.6 | 5,150.2 | 1,256.4 | 66,218 / 17,088 / 24,978 |
| 8 floats | Kafka read | 73.4 | 49.3 | 62.6 | 488 / 360 / 520 |
| 8 doubles | Kafka read | 74.4 | 50.3 | 69.8 | 592 / 376 / 608 |

1. **Typed loops alone missed the target.** Calling the primitive writer
   methods and the specialized array builders removed boxing. The 1,024-element
   binary round trips improved by 1.51× and 1.43×. These loops used the least
   memory on reads, but retained per-element calls and buffer checks.
2. **Copying a whole block improved large messages but hurt small reads.**
   This version reserved a complete block in the writer and read the first
   block into a temporary byte array when the input size was known or the
   count fit Avro's initial capacity. Reading eight floats cost 160 extra
   bytes and 13.3 ns compared with the typed loop. The temporary also grew
   with the full payload for large array-backed inputs. Discarded this version.
3. **Bounded copies with scalar handling for small arrays.** The first bounded
   version caps temporary buffers and keeps the fast copy for large messages.
   The sizes 8 and 128 informed the cutoffs. The exact crossover depends
   on the JVM and hardware.

## Confirmation

The [confirmation runs](confirm.csv.gz) used `2cbc6461` and `d396efc7`.
The array was always the last field in the measured array records, so
these writes avoided the cost of growing the buffer for subsequent fields.
Each comparison measured the original, the bounded
version, the bounded version again and the original again, in four fresh
JVMs per input. The table shows both comparisons in that order. Throughput
ratio is original time divided by bounded time, so 2× means 100% more records
per second. The binary times include both writing and reading, in ns/record.

| Input | Binary, original → bounded | Binary, repeat | Binary ratio | Kafka write ratio | Kafka read ratio |
| --- | ---: | ---: | ---: | ---: | ---: |
| 8 floats | 118.9 → 76.7 | 132.6 → 60.1 | 1.55× / 2.21× | 1.33× / 1.35× | 1.35× / 1.39× |
| 128 floats | 687.2 → 156.7 | 692.7 → 120.2 | 4.38× / 5.76× | 7.08× / 7.22× | 4.43× / 4.86× |
| 1,024 floats | 6,283.1 → 848.9 | 6,091.1 → 721.3 | 7.40× / 8.44× | 26.96× / 10.81× | 11.87× / 7.75× |
| 4,096 floats | 24,841.8 → 3,021.3 | 24,465.9 → 2,914.1 | 8.22× / 8.40× | 10.12× / 10.14× | 6.55× / 6.77× |
| 8 doubles | 112.5 → 69.0 | 111.1 → 62.4 | 1.63× / 1.78× | 1.57× / 1.54× | 1.48× / 1.43× |
| 128 doubles | 838.2 → 208.2 | 854.9 → 193.9 | 4.03× / 4.41× | 4.79× / 6.11× | 3.20× / 3.67× |
| 1,024 doubles | 7,723.6 → 1,374.4 | 7,786.2 → 1,473.8 | 5.62× / 5.28× | 6.94× / 6.63× | 4.64× / 4.48× |
| 4,096 doubles | 30,408.9 → 6,394.8 | 30,797.3 → 6,475.4 | 4.76× / 4.76× | 7.72× / 7.65× | 4.22× / 4.18× |
| Order | 1,370.7 → 1,309.8 | 1,386.5 → 1,332.6 | 1.05× / 1.04× | 1.00× / 1.04× | 0.95× / 1.02× |

For 1,024 floats, the round trip allocated 41,385 bytes/record originally
and 12,569 or 12,681 bytes with bounded copies. For doubles those figures
were 66,218 and 25,034 or 25,058. Bounded copies cost more on large reads
than the exploratory whole-block version. For example, at 4,096 doubles
the builder and chunks used about 74 KB per Kafka read versus 66 KB in
that experiment and 156 KB originally. For 4,096 floats the bounded Kafka
read took 1,962–2,011 ns versus 1,429 ns for the whole-block experiment
(about 1.4× as long). For doubles it took 3,690–3,789 ns versus 2,464 ns
(about 1.5× as long). These measurements came from separate runs.

The first 1,024-float Kafka baseline was unusually slow in both directions.
Writes took 8,649 ns versus 3,453 ns on repeat, and reads took 4,827 ns
versus 3,158 ns. Treat both 26.96× and 11.87× as outliers. The repeat
measured 10.81× for writes and 7.75× for reads. The control's Kafka read
changed direction between runs.
The [comparison script](compare.py) prints all per-JVM medians, including
allocations and both directions, from the raw windows.

## Review comparison

The [review runs](review.csv.gz) compare the first bounded codecs
(`b2a9b620`, same production sources as `d396efc7`) with `d518549c`.
Each input ran in four fresh JVMs in the order bounded, revised, revised,
bounded. The input values, per-record units and timing method match the
confirmation runs. Host load varied substantially, so the allocation
counts are more useful than small timing differences.

The table gives median bytes allocated per Kafka message and the throughput
ratio for each run order. Each allocation column spans the two JVM medians.

| Input | Operation | Bounded B/record | Revised B/record | Throughput ratios |
| --- | --- | ---: | ---: | ---: |
| 1,536 floats | Read | 27,104–27,120 | 10,624–10,648 | 2.55× / 2.61× |
| 1,536 doubles | Read | 53,728–53,744 | 20,888–20,912 | 2.46× / 2.55× |
| 4,096 floats | Read | 37,344 | 20,888–20,904 | 1.69× / 1.73× |
| 4,096 doubles | Read | 74,224 | 41,384–41,392 | 1.86× / 1.40× |
| 1,024 floats, array last | Write | 8,456 | 8,584 | 0.96× / 1.30× |
| 1,024 floats, two trailing fields | Write | 16,712 | 8,616–8,640 | 4.25× / 0.76× |
| 1,024 floats, restored before first use | Write | 8,456 | 8,584 | 0.99× / 0.98× |
| 1,024 floats, restored after first use | Write | 36,944 | 8,584 | 8.93× / 9.25× |
| 1,024 floats, restored after first use | Read | 20,840 | 8,600–8,616 | 7.24× / 7.39× |

* **Known input length.** Filling the first block directly removed the
  intermediate builder for single-block messages above 1,024 elements.
  The byte buffer still holds at most 1,024 elements. A stream with an
  unknown remaining size still allocates in chunks.
* **Trailing fields.** The `tail` fixture adds a timestamp and a boolean
  after the array. The first revision reserved 128 extra bytes on growth
  to avoid copying the payload again for those fields. The two timings
  disagreed, while allocation nearly halved in both runs. Follow-up review
  measurements found a consistent benefit for `tail` in 11 paired runs,
  but slower writes when 1,024 floats or 1,536 doubles ended the record.
  That prompted the comparison below.
* **Java serialization.** Saving a fresh `GenericSerde` (`restored`) did
  not reproduce the slowdown. Using it once before saving it (`primed`)
  did. The revised checks recognize restored built-in codecs while preserving
  custom boxing functions. Only Kafka uses the restored serde in these cases.
  The binary round trip uses the original codecs as a control.

## Space for trailing fields

The [writer trial](headroom.csv.gz) compares the original bounded writer
(`b2a9b620`, no extra room), the first revision (`d518549c`, 128 bytes)
and the final writer (`22013491`, 64 bytes). Each input ran in six
fresh JVMs, first in that order and then in reverse. The only production
change between the last two versions is the amount of spare room requested
when an array grows the buffer. The zero-byte version also predates the
reader and serialization changes, so this comparison focuses on Kafka
writes with fresh serdes.

Each cell below gives the two median times in ns per Kafka write, with the
forward run first. The ratio compares the final writer with the 128-byte
version. A value above 1 means higher throughput with 64 bytes.

| Input | No extra room | 128 bytes | 64 bytes | 64 vs 128 |
| --- | ---: | ---: | ---: | ---: |
| 1,024 floats, array last | 317.8 / 318.6 | 347.4 / 353.6 | 317.3 / 321.1 | 1.09× / 1.10× |
| 1,536 doubles, array last | 1,051.9 / 1,006.7 | 1,075.2 / 1,102.4 | 998.5 / 1,001.2 | 1.08× / 1.10× |
| 1,024 floats, two trailing fields | 478.4 / 492.6 | 278.4 / 284.1 | 278.5 / 296.6 | 1.00× / 0.96× |
| 1,024 doubles, array last | 739.2 / 723.4 | 719.2 / 695.9 | 713.5 / 685.1 | 1.01× / 1.02× |
| 1,536 floats, array last | 500.9 / 493.1 | 502.6 / 508.7 | 500.3 / 500.5 | 1.00× / 1.02× |

We kept 64 bytes. It recovered the throughput lost on the first two
array-last inputs and saved 64 bytes per write against 128 bytes for all
four array-last inputs. With the timestamp and boolean after the array,
64 bytes delivered 1.72× and 1.66× the throughput of no extra room and
reduced allocation from 16,712 to 8,552 bytes. The 128-byte version was
up to 4% faster on that input. Larger trailing fields can still force a
second copy, particularly when they need between 65 and 128 bytes.
The best setting may vary with the hardware and record layout.

## Method and limitations

The [standalone trial](BatchTrial.scala) runs in the repository's Nix Java 21
shell with Temurin 21.0.13+9, Scala 3.3.9 and Avro 1.12.2. The host was an
Apple M4 Max with 16 cores and 128 GiB on macOS 27.2.1. Other jobs shared the
machine. Three attempts to launch the new [single-message JMH fixture](../../src/main/scala/benchmarks/performance/FloatingPointArrayBenchmarks.scala)
stopped at the shared JMH lock, including one after waiting for the previous
holder. They produced no scores. The reviewer later ran that fixture with
one fork per version and reported gains from 128 elements up. The archived
tables here all come from the separate batch workload using the public APIs
and JDK timers. They do not measure data file throughput.

Each JVM uses a 512 MiB fixed heap, one worker and 64 distinct records from
a fixed seed. Setup checks every decoded record and verifies that the
concatenated Kafka messages match the stream exactly. The comparison checks
wire length and CRC32 across versions. The binary round trip opens and closes
both streams, writes all records into a reset output buffer, copies the
bytes and reads every record. Kafka uses one prepared `GenericSerde` per JVM
with one call per message and no broker. Reads use precomputed bytes. Every
result escapes through a volatile field.

Each operation gets four warmups and five measured windows of at least
200 ms. Each window runs complete batches and records elapsed nanoseconds
and current-thread allocated bytes, both divided by records processed.
The tables use the median of those five values per JVM. Allocation excludes
retained heap and work on other threads. These short trials do not establish
confidence intervals or performance on another host.

## Reproduce

From the candidate checkout, regenerate the tables from the four archived
logs, or run the comparison again with a fresh scratch directory. To try
the [typed loops](loops.patch.gz) or [whole-block copy](bulk.patch.gz)
again, apply the corresponding decompressed patch to a fresh export of
`2cbc6461` in place of the bounded version. Each patch is independent.

```sh
report=benchmarks/results/floating-point-arrays
nix develop .#java21 --command python3 "$report/compare.py"
work=$(mktemp -d)
mkdir "$work/before" "$work/bounded" "$work/revised" "$work/final"
git archive 2cbc6461e0a9543f79d80294137d9d1b7844f92d | tar -x -C "$work/before"
git archive b2a9b620025244d088ad5f8ea03f97cd077bf246 | tar -x -C "$work/bounded"
git archive d518549c831de0c5c6900a04fc1f4b71738c923e | tar -x -C "$work/revised"
git archive 22013491abb387d5fefaa842166cf07c22f75e8e | tar -x -C "$work/final"
for side in before bounded revised final; do
  cp "$report/BatchTrial.scala" "$work/$side/benchmarks/src/main/scala/benchmarks/performance/"
  nix develop .#java21 --command bash -ec '
    cd "$1"
    sbt -batch -Dsbt.server.autostart=false "benchmarks/compile" "export benchmarks/Compile/fullClasspath"
  ' bash "$work/$side"
done
nix develop .#java21 --command bash -ec '
  cd "$1"
  measure() {
    local shape="$1" side cpfile
    shift
    for side in "$@"; do
      cpfile="$side/benchmarks/target/streams/compile/fullClasspath/_global/streams/export"
      echo "trial,$side,$shape"
      java -Xms512m -Xmx512m -cp "$(cat "$cpfile")" benchmarks.performance.BatchTrial "${shape%-*}" "${shape#*-}"
    done
  }
  for shape in float-1024 double-1024 float-8 double-8 float-128 double-128 float-4096 double-4096 order-0; do
    measure "$shape" before bounded bounded before
  done > confirm.csv
  for shape in float-1024 tail-1024 restored-1024 float-1536 double-1536 float-4096 double-4096 primed-1024; do
    measure "$shape" bounded revised revised bounded
  done > review.csv
  for shape in float-1024 double-1536 tail-1024 double-1024 float-1536; do
    measure "$shape" bounded revised final final revised bounded
  done > headroom.csv
' bash "$work"
nix develop .#java21 --command python3 "$report/compare.py" "$work/confirm.csv"
nix develop .#java21 --command python3 "$report/compare.py" "$work/review.csv" --review
nix develop .#java21 --command python3 "$report/compare.py" "$work/headroom.csv" --headroom
```
