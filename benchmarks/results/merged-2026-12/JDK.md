# Same merged bytecode on two Temurin JDKs

Across 11 matched cases the median change in time was +0.3%. 0 took over 10% less time and 0 took over 10% more time.

Of 11 cases allocating at least 1 B/op on the left, 0 allocated half as much or less on the right.
Allocation changes below that baseline threshold are omitted. Times for throughput cases are reciprocals of the reported throughput.

| Benchmark | Parameters | Java 21 ns/op | Java 25 ns/op | Time | Java 21 B/op | Java 25 B/op | Allocation |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| BinaryStreamBenchmarks.readBatch | — | 51,590.35 | 48,491.29 | -6.0% | 166,376.71 | 166,096.67 | -0.2% |
| BinaryStreamBenchmarks.readSingle | — | 2,133.58 | 2,167.85 | +1.6% | 7,464.03 | 7,276.03 | -2.5% |
| BinaryStreamBenchmarks.writeBatch | — | 32,396.58 | 30,316.28 | -6.4% | 10,752.45 | 10,752.42 | -0.0% |
| BinaryStreamBenchmarks.writeSingle | — | 1,537.62 | 1,496.73 | -2.7% | 7,356.03 | 7,170.27 | -2.5% |
| DataStreamBenchmarks.readBatchEmbeddedSchema | — | 69,610.78 | 66,226.60 | -4.9% | 272,381.26 | 269,720.92 | -1.0% |
| DataStreamBenchmarks.readBatchGivenSchema | — | 70,898.18 | 71,358.45 | +0.6% | 278,832.97 | 275,556.99 | -1.2% |
| DataStreamBenchmarks.writeBatch | — | 39,146.56 | 39,654.66 | +1.3% | 202,320.84 | 204,752.85 | +1.2% |
| DomainCodecBenchmarks.decodeOrder | — | 239.09 | 243.88 | +2.0% | 896.00 | 896.00 | +0.0% |
| DomainCodecBenchmarks.encodeOrder | — | 375.08 | 376.17 | +0.3% | 2,520.01 | 2,616.01 | +3.8% |
| KafkaSerdeBenchmarks.deserialize | — | 842.63 | 779.73 | -7.5% | 2,728.01 | 2,728.01 | -0.0% |
| KafkaSerdeBenchmarks.serialize | — | 489.13 | 497.64 | +1.7% | 1,560.01 | 1,560.01 | +0.0% |
