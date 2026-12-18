# Writes the files in ../external with the schemas of the two released versions. See ../README.md.
# It uses fastavro, which shares no code with the Avro library for Java that avro4s uses.
import io, json, pathlib
from fastavro import json_writer, parse_schema, schemaless_writer, writer

ROOT = pathlib.Path(__file__).resolve().parent.parent
FIRST = {"id": "a", "amount": 7}
SECOND = {"id": "", "amount": 1}
VALUES = {
    "event": [FIRST, SECOND],
    "list": [[FIRST, SECOND]],
    "map": [{"k": FIRST}],
    "envelope": [{"event": FIRST, "tail": 41}, {"event": SECOND, "tail": 42}],
    "batch": [{"events": [FIRST, SECOND], "byKey": {"k": FIRST}, "tail": 43}],
    "only": [{}, {}],
}

for version in ["5.1.0", "5.5.0"]:
    out = ROOT / "external" / version
    out.mkdir(parents=True, exist_ok=True)
    for name, values in VALUES.items():
        schema = parse_schema(json.loads((ROOT / version / f"{name}.avsc").read_text()))
        # The sync marker is usually random. With this one the files are always the same.
        with open(out / f"{name}.avro", "wb") as file:
            writer(file, schema, values, sync_marker=name.encode().ljust(16, b"-"), metadata={"written.by": "fastavro"})
        # fastavro 1.12.2 cannot write a record without fields as JSON.
        if name != "only":
            with open(out / f"{name}.json", "w") as file:
                json_writer(file, schema, values)
        # Both implementations write the same raw bytes, so those of avro4s are enough to keep.
        raw = io.BytesIO()
        for value in values:
            schemaless_writer(raw, schema, value)
        released = (ROOT / version / f"{name}.bin").read_bytes()
        assert raw.getvalue() == released, f"{version}/{name}: {raw.getvalue().hex()} and {released.hex()}"
print("wrote the external files, and the raw bytes agree")
