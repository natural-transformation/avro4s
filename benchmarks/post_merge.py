"""Reproduce the allocation comparison after merging the schema retention fix.

Run inside the repository Java 21 Nix shell. Each tree is exported from Git
into an empty scratch directory so local edits cannot enter the comparison.
"""
import argparse
import gzip
import json
from pathlib import Path
import re
import subprocess
import tarfile


BEFORE = "c2f7f5764fef82f0987196dc36a2bac264e1f0d5"
AFTER = "0c6c0443d44183ba6b4cd258903a5a9eefb5277d"
PERF = Path("benchmarks/src/main/scala/benchmarks/performance")


def export(ref, dest, *paths):
    with subprocess.Popen(["git", "archive", ref, *paths], stdout=subprocess.PIPE) as git:
        with tarfile.open(fileobj=git.stdout, mode="r|") as archive:
            archive.extractall(dest, filter="data")
        if git.wait():
            raise RuntimeError(f"git archive failed for {ref}")


def prepare(work):
    for label, ref in [("before", BEFORE), ("after", AFTER)]:
        root = work / label
        root.mkdir()
        export(ref, root)
        if label == "before":
            # Use identical fixtures and remove exactly the nine benchmarks
            # whose classes or setup require the new direct API.
            export(AFTER, root, "build.sbt", ".jvmopts", str(PERF))
            (root / PERF / "DirectDecodeBenchmarks.scala").unlink()
            for name in ["RecordCodecBenchmarks.scala", "DomainCodecBenchmarks.scala"]:
                path = root / PERF / name
                code, count = re.subn(
                    r"  // The direct path writes the same bytes.*?\n  \}\n",
                    "", path.read_text(), flags=re.S)
                assert count == 1, name
                path.write_text(re.sub(r"  @Benchmark def prepareDirectWriter.*\n", "", code))
        subprocess.run(["sbt", "-batch", "-Dsbt.server.autostart=false",
                        "benchmarks/Jmh/compile", "export benchmarks/Jmh/fullClasspath"],
                       cwd=root, check=True)


def measure(work, label, java, pattern, forks, name):
    root = work / label
    cp = root / "benchmarks/target/streams/jmh/fullClasspath/_global/streams/export"
    subprocess.run([java, "-version"], check=True)
    subprocess.run([java, "-cp", cp.read_text().strip(), "org.openjdk.jmh.Main",
                    "-f", str(forks), "-wi", "3", "-w", "500ms", "-i", "5",
                    "-r", "500ms", "-prof", "gc", "-foe", "true", "-rf", "json",
                    "-rff", str(work / (name + ".json")), pattern],
                   cwd=root / "benchmarks", check=True)
    raw = work / (name + ".json")
    data = json.loads(raw.read_text())
    print(f"{len(data)} cases in {raw}")
    raw.with_suffix(".json.gz").write_bytes(gzip.compress(raw.read_bytes(), mtime=0))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("work", type=Path)
    parser.add_argument("action", choices=["prepare", "before", "after"])
    parser.add_argument("--java", default="java")
    parser.add_argument("--name")
    parser.add_argument("--pattern", default=r"benchmarks\.performance\..*")
    parser.add_argument("--forks", type=int, default=2)
    args = parser.parse_args()
    work = args.work.resolve()
    if args.action == "prepare":
        prepare(work)
    else:
        measure(work, args.action, args.java, args.pattern, args.forks, args.name or args.action)
