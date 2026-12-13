"""Print the release comparison from paired, gzip-compressed JMH reports."""
import gzip
import json
import math
from pathlib import Path
import sys


CASES = {
    "BinaryStreamBenchmarks": ["readBatch", "writeBatch", "readSingle", "writeSingle"],
    "DataStreamBenchmarks": ["readBatchGivenSchema", "writeBatch"],
    "KafkaSerdeBenchmarks": ["serialize", "deserialize"],
    "MessageStreamBenchmarks": ["readTiny", "writeTiny"],
}
EXPECTED = [f"{suite}.{method}" for suite, methods in CASES.items() for method in methods]


def read(path):
    with gzip.open(path, "rt") as source:
        rows = json.load(source)
    result = {}
    for row in rows:
        key = row["benchmark"].removeprefix("benchmarks.performance.")
        if key in result or key not in EXPECTED or row.get("params"):
            raise ValueError(f"{path}: unexpected or repeated case {key}")
        time = row["primaryMetric"]
        alloc = row["secondaryMetrics"]["gc.alloc.rate.norm"]
        settings = (row["mode"], row["threads"], row["forks"], row["warmupIterations"],
                    row["warmupTime"], row["measurementIterations"], row["measurementTime"],
                    time["scoreUnit"], alloc["scoreUnit"])
        if settings != ("avgt", 1, 2, 3, "500 ms", 5, "500 ms", "ns/op", "B/op"):
            raise ValueError(f"{path}: unexpected measurement settings for {key}: {settings}")
        for metric in (time, alloc):
            if ([len(fork) for fork in metric["rawData"]] != [5, 5]
                    or not math.isfinite(metric["score"]) or metric["score"] <= 0):
                raise ValueError(f"{path}: invalid measurements for {key}")
        runtime = (row["jdkVersion"], row["vmName"], row["vmVersion"], row["jvmArgs"], row["jmhVersion"])
        result[key] = (time["score"], alloc["score"], runtime)
    if set(result) != set(EXPECTED):
        raise ValueError(f"{path}: missing {set(EXPECTED) - result.keys()}")
    return result


def compare(directory, suffix):
    before, after = (read(directory / f"{side}{suffix}.json.gz") for side in ("before", "after"))
    lines = ["| Workload | 5.3.0 B/op | Candidate B/op | Allocation | 5.3.0 ns/op | Candidate ns/op | Time |",
             "| --- | ---: | ---: | ---: | ---: | ---: | ---: |"]
    for key in EXPECTED:
        t0, a0, vm0 = before[key]
        t1, a1, vm1 = after[key]
        if vm0 != vm1:
            raise ValueError(f"Different runtime or flags for {key}")
        lines.append(f"| {key} | {a0:,.1f} | {a1:,.1f} | {a1/a0-1:+.1%} | "
                     f"{t0:,.1f} | {t1:,.1f} | {t1/t0-1:+.1%} |")
    return "\n".join(lines)


if __name__ == "__main__":
    directory = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).parent
    print("## Baseline first\n")
    print(compare(directory, ""))
    print("\n## Candidate first\n")
    print(compare(directory, "-repeat"))
