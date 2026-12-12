# Reverse-order recheck

Across 4 matched cases the median change in time was -8.8%. 2 took over 10% less time and 0 took over 10% more time.

Of 4 cases allocating at least 1 B/op on the left, 3 allocated half as much or less on the right.
Allocation changes below that baseline threshold are omitted. Times for throughput cases are reciprocals of the reported throughput.

| Benchmark | Parameters | #26 ns/op | #25 ns/op | Time | #26 B/op | #25 B/op | Allocation |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| MessageFileBenchmarks.write | size=1300 | 1,339.21 | 1,079.08 | -19.4% | 1,784.02 | 0.01 | -100.0% |
| MessageFileBenchmarks.write | size=520 | 596.38 | 509.21 | -14.6% | 1,016.01 | 0.01 | -100.0% |
| MessageFileBenchmarks.write | size=800 | 740.70 | 717.95 | -3.1% | 1,384.01 | 0.01 | -100.0% |
| ScalarTypeCodecBenchmarks.localTimeEncode | — | 1.57 | 1.53 | -2.3% | 24.00 | 24.00 | -0.0% |
