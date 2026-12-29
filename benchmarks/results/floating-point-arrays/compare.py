"""Verify the standalone batch trial logs and print per-record medians."""
from collections import defaultdict
import csv
import gzip
from pathlib import Path
from statistics import median
import sys


OPERATIONS = ("binary-round-trip", "kafka-write", "kafka-read")
SHAPES = [f"{kind}-{size}" for kind in ("float", "double") for size in (8, 128, 1024, 4096)]
REVIEW_SHAPES = ["float-1024", "tail-1024", "restored-1024", "primed-1024",
                 "float-1536", "double-1536", "float-4096", "double-4096"]
HEADROOM_SHAPES = ["float-1024", "double-1536", "tail-1024", "double-1024", "float-1536"]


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


def show(path, mode):
    if mode == "--headroom":
        shapes, order = HEADROOM_SHAPES, ["bounded", "revised", "final", "final", "revised", "bounded"]
    elif mode == "--review":
        shapes, order = REVIEW_SHAPES, ["bounded", "revised", "revised", "bounded"]
    elif mode == "--exploratory":
        shapes, order = SHAPES, ["before", "loops", "bulk"]
    else:
        shapes, order = SHAPES + ["order-0"], ["before", "bounded", "bounded", "before"]
    for shape, op, runs in read(path, shapes, order):
        times = " | ".join(f"{r[2]:,.1f}" for r in runs)
        alloc = " / ".join(f"{r[3]:,.0f}" for r in runs)
        if mode == "--headroom":
            # Compare 64 bytes with 128 bytes and with no extra room, in both orders.
            a, b, c, d, e, f = (r[2] for r in runs)
            times += f" | {b/c:.2f}× / {e/d:.2f}× | {a/c:.2f}× / {f/d:.2f}×"
        elif mode != "--exploratory":
            a, b, c, d = (r[2] for r in runs)
            times += f" | {a/b:.2f}× / {d/c:.2f}×"
        print(f"| {shape} | {op} | {times} | {alloc} |")


if __name__ == "__main__":
    if len(sys.argv) > 1:
        show(Path(sys.argv[1]), sys.argv[2] if len(sys.argv) > 2 else None)
    else:
        show(Path(__file__).with_name("trial.csv.gz"), "--exploratory")
        show(Path(__file__).with_name("confirm.csv.gz"), None)
        show(Path(__file__).with_name("review.csv.gz"), "--review")
        show(Path(__file__).with_name("headroom.csv.gz"), "--headroom")
