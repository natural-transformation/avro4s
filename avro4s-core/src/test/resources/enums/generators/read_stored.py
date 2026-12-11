# Writes to ../stored.txt which symbols are in the data files here, as fastavro reads them. See ../README.md.
import pathlib
from fastavro import reader

ROOT = pathlib.Path(__file__).resolve().parent.parent


def line(r):
    named = ",".join(f"{key}={r['colours'][key]}" for key in sorted(r["colours"]))
    return f"{r['id']} {r['size']} {r['colour']} {r['heat']} {r['spare'] or 'none'} {','.join(r['sizes'])} {named}"


stored = []
for path in [*sorted((ROOT / "external").glob("*.avro")), *sorted((ROOT / "released").glob("*.avro"))]:
    with open(path, "rb") as file:
        stored += [f"{path.parent.name}/{path.stem}: {line(r)}" for r in reader(file)]

(ROOT / "stored.txt").write_text("\n".join(stored) + "\n")
print(f"{len(stored)} records")
