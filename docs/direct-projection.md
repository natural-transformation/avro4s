# Direct record projection

Retained after correctness tests and a before/after JMH allocation comparison.
Binary streams and data files can read a narrow projection without allocating a
generic record tree. The data-file path uses the writer
schema from the actual header.

Eligibility is deliberately conservative:

- The decoder is exactly avro4s's derived `RecordDecoder`, with a compiler-generated
  product mirror. Custom decoders and subclasses keep generic resolution.
- Both schemas describe the same record name, without record aliases or logical
  types. The writer has strictly more fields.
- Every reader field corresponds to a constructor parameter in the same order;
  retained names and schemas are identical and require no alias, promotion,
  default, missing parameter, or parameter annotation handling.
- Retained fields use canonical built-in decoders for byte, short, int, long,
  float, double, boolean, string, byte arrays or byte buffers, with their matching
  primitive/bytes/fixed schemas and no logical types. Collections, options,
  nested records, enums and custom/mapped decoders fall back.

Preparation uses the reader's schema objects. Eligibility checks neither prepare
custom decoders nor evaluate defaults. Omitted fields use Avro's own skip
operation, preserving its validation and allocation-limit behavior. All trailing
omitted bytes are consumed before invoking a constructor, including for a record
with no retained fields. Constructor failures, including fatal errors, leave the
input at the next datum; conversion and error wrapping at stream boundaries stay
unchanged. Disabling Avro's fast reader disables this path too.

## Measurement

Baseline: production commit `0c6c0443`, with the new tests and benchmark added first.
Candidate: the production sources listed in
[`candidate-sources.sha256`](../benchmarks/results/direct-projection/candidate-sources.sha256).
Both runs used the same repository Nix shell, Eclipse Adoptium Java 21.0.13,
JMH 1.37, one thread, two forks, a fixed 512 MiB heap, two 300 ms warmups and
three 300 ms measurements per fork. The machine was shared. Allocation is the
basis for retention; timing is not evidence of a universal speedup. In particular,
the 32-dropped-field, 128-record binary case was about 13% slower, and unchanged
data-file controls also had substantial timing variation.

The fixture retains a long, a string and a boolean. Dropped string fields appear
before and after them. Each operation constructs, reads and closes a complete
stream/file, including codec preparation. Zero dropped fields is the existing
equal-schema direct-path control. Each fixture checks the decoded id checksum in
setup; correctness tests cover every retained field.

| Method | Dropped fields | Records | Baseline B/op | Candidate B/op | Change |
| --- | ---: | ---: | ---: | ---: | ---: |
| binaryStream | 0 | 1 | 640.0 | 640.0 | -0.0% |
| binaryStream | 0 | 128 | 14,896.1 | 14,904.1 | +0.1% |
| binaryStream | 4 | 1 | 2,157.6 | 584.0 | -72.9% |
| binaryStream | 4 | 128 | 28,124.1 | 14,825.0 | -47.3% |
| binaryStream | 32 | 1 | 3,176.0 | 696.0 | -78.1% |
| binaryStream | 32 | 128 | 29,096.2 | 14,908.9 | -48.8% |
| dataFile | 0 | 1 | 19,234.0 | 19,268.6 | +0.2% |
| dataFile | 0 | 128 | 35,888.1 | 35,938.3 | +0.1% |
| dataFile | 4 | 1 | 26,012.7 | 24,029.3 | -7.6% |
| dataFile | 4 | 128 | 65,480.9 | 49,974.2 | -23.7% |
| dataFile | 32 | 1 | 64,908.4 | 61,944.5 | -4.6% |
| dataFile | 32 | 128 | 155,306.2 | 140,013.4 | -9.8% |

Projected binary streams allocate 47–78% less and projected data files 5–24% less.
Equal-schema controls stay within 0.2%. Raw results, including timing confidence
intervals and per-fork measurements, are retained as
[`baseline.json.gz`](../benchmarks/results/direct-projection/baseline.json.gz) and
[`candidate.json.gz`](../benchmarks/results/direct-projection/candidate.json.gz).

Run the same command against each revision, preserving the benchmark source:

```sh
nix develop --command sbt 'benchmarks/Jmh/run -f 2 -wi 2 -i 3 -w 300ms -r 300ms -prof gc -foe true -rf json -rff /tmp/projection.json benchmarks.performance.ProjectionDecodeBenchmarks.*'
```

Correctness coverage includes leading/middle/trailing projection, empty retained
records, every accepted leaf type, malformed skipped data, ignored enum indexes,
constructor failures and later records, and fallback eligibility. Schema evolution
and direct failure suites were also run. Expanding eligibility to custom codecs,
collections, nested projections, aliases, defaults or promotions remains deferred
until separate semantic tests and measurements justify it.

Validation completed on Nix-managed Java 21:

- Before implementation: `avro4s-core/testOnly com.sksamuel.avro4s.codecs.DirectProjectionTest`
  passed all 6 initial parity tests, then the baseline JMH run completed.
- Candidate focused projection, evolution and failure suites passed 33 tests;
  the identical JMH command completed without fixture failures.
- After additional leaf and fatal-error coverage: `nix develop --command sbt test`
  passed 1,204 core, 24 Kafka and 3 Cats tests.
- `git diff --check` and the measured source hashes passed.
