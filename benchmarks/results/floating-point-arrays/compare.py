"""Verify the standalone batch trial logs and print per-record medians."""
from collections import defaultdict
import csv
import gzip
from pathlib import Path
from statistics import median
import sys


OPERATIONS = ("binary-round-trip", "kafka-write", "kafka-read")
SHAPES = [f"{kind}-{size}" for kind in ("float", "double") for size in (8, 128, 1024, 4096)]


def read(path, shapes, order):
    results = defaultdict(list)
    with (gzip.open if path.suffix == ".gz" else open)(path, "rt") as source:
        rows = csv.reader(source)
        for marker, version, shape in rows:
            assert marker == "trial" and shape in shapes
            wire = next(rows)
            assert wire[0].startswith("bytes=") and wire[1].startswith("crc32=")
            for operation in OPERATIONS:
                times, allocations = [], []
                for i in range(1, 6):
                    name, iteration, records, elapsed, allocated = next(rows)
                    assert name == operation and int(iteration) == i
                    assert int(records) > 0 and int(records) % 64 == 0
                    assert int(elapsed) >= 200_000_000 and int(allocated) >= 0
                    times.append(int(elapsed) / int(records))
                    allocations.append(int(allocated) / int(records))
                results[shape, operation].append((version, wire, median(times), median(allocations)))
    for shape in shapes:
        for operation in OPERATIONS:
            runs = results[shape, operation]
            assert [r[0] for r in runs] == order, (shape, operation)
            assert all(r[1] == runs[0][1] for r in runs), (shape, "wire mismatch")
            yield shape, operation, runs


def show(path, exploratory):
    order = ["before", "loops", "bulk"] if exploratory else ["before", "bounded", "bounded", "before"]
    shapes = SHAPES if exploratory else SHAPES + ["order-0"]
    for shape, op, runs in read(path, shapes, order):
        times = " | ".join(f"{r[2]:,.1f}" for r in runs)
        alloc = " / ".join(f"{r[3]:,.0f}" for r in runs)
        if not exploratory:
            a, b, c, d = (r[2] for r in runs)
            times += f" | {a/b:.2f}× / {d/c:.2f}×"
        print(f"| {shape} | {op} | {times} | {alloc} |")


if __name__ == "__main__":
    if len(sys.argv) > 1:
        show(Path(sys.argv[1]), "--exploratory" in sys.argv)
    else:
        show(Path(__file__).with_name("trial.csv.gz"), True)
        show(Path(__file__).with_name("confirm.csv.gz"), False)
