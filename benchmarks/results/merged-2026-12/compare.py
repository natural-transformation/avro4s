"""Rebuild CODECS.md, JDK.md and RECHECK.md from the compressed JMH runs."""
import gzip
import json
import statistics
from pathlib import Path


ROOT = Path(__file__).parent


def load(name):
    rows = {}
    with gzip.open(ROOT / f"{name}.json.gz", "rt") as source:
        for case in json.load(source):
            key = (case["benchmark"].removeprefix("benchmarks.performance."),
                   tuple(sorted(case.get("params", {}).items())))
            assert key not in rows
            assert case["forks"] == 2 and case["threads"] == 1
            assert case["measurementIterations"] == 5 and case["warmupIterations"] == 3
            score = case["primaryMetric"]
            alloc = case["secondaryMetrics"]["gc.alloc.rate.norm"]
            assert score["scoreUnit"] in ("ns/op", "ops/s") and alloc["scoreUnit"] == "B/op"
            ns = score["score"] if score["scoreUnit"] == "ns/op" else 1e9 / score["score"]
            rows[key] = (ns, alloc["score"], case["jvmArgs"])
    return rows


def report(path, heading, left, right, before, after):
    keys = sorted(before.keys() & after.keys())
    ratios = [after[k][0] / before[k][0] for k in keys]
    alloc = [after[k][1] / before[k][1] for k in keys if before[k][1] >= 1]
    lines = [
        f"# {heading}", "",
        f"Across {len(keys)} matched cases the median change in time was "
        f"{statistics.median(ratios) - 1:+.1%}. "
        f"{sum(x < 0.9 for x in ratios)} took over 10% less time and "
        f"{sum(x > 1.1 for x in ratios)} took over 10% more time.", "",
        f"Of {len(alloc)} cases allocating at least 1 B/op on the left, "
        f"{sum(x <= 0.5 for x in alloc)} allocated half as much or less on the right.",
        "Allocation changes below that baseline threshold are omitted. "
        "Times for throughput cases are reciprocals of the reported throughput.", "",
        f"| Benchmark | Parameters | {left} ns/op | {right} ns/op | Time | {left} B/op | {right} B/op | Allocation |",
        "| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |"
    ]
    for key in keys:
        name, params = key
        t0, a0, flags0 = before[key]
        t1, a1, flags1 = after[key]
        assert flags0 == flags1, key
        settings = ", ".join(f"{k}={v}" for k, v in params) or "—"
        delta = f"{a1/a0-1:+.1%}" if a0 >= 1 else "—"
        lines.append(f"| {name} | {settings} | {t0:,.2f} | {t1:,.2f} | {t1/t0-1:+.1%} | "
                     f"{a0:,.2f} | {a1:,.2f} | {delta} |")
    (ROOT / path).write_text("\n".join(lines) + "\n")
    print(heading, lines[2], lines[4])


if __name__ == "__main__":
    before, after, jdk25 = map(load, ("before", "after", "jdk25"))
    assert (len(before), len(after), len(jdk25)) == (224, 233, 11)
    assert before.keys() <= after.keys() and jdk25.keys() <= after.keys()
    report("CODECS.md", "Direct codecs after schema release", "#26", "#25", before, after)
    report("JDK.md", "Same merged bytecode on two Temurin JDKs", "Java 21", "Java 25", after, jdk25)
    repeat_before, repeat_after = map(load, ("before-repeat", "after-repeat"))
    assert len(repeat_before) == 4 and repeat_before.keys() == repeat_after.keys()
    report("RECHECK.md", "Reverse-order recheck", "#26", "#25", repeat_before, repeat_after)
