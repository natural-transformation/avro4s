# Writes the files in ../external. See ../README.md.
# It uses fastavro, which shares no code with the Avro library for Java that avro4s uses.
import json, pathlib
from fastavro import json_writer, parse_schema, schemaless_writer, writer

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "external"
OUT.mkdir(exist_ok=True)


def enums(schema):
    """The symbols of each enum, by its name."""
    found = {}

    def walk(node):
        if isinstance(node, dict):
            if node.get("type") == "enum":
                found[node["name"].split(".")[-1]] = node["symbols"]
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)

    walk(schema)
    return found


def records(schema):
    """Twelve records. Every symbol of the schema is in most of the fields."""
    e = enums(schema)
    size, colour, heat = e["Size"], e["Colour"], e["Temperature"]
    return [{
        "id": i,
        "size": size[i % len(size)],
        "colour": colour[i % len(colour)],
        "heat": heat[i % len(heat)],
        "spare": size[(i + 1) % len(size)] if i % 2 == 0 else None,
        "sizes": [size[(i + k) % len(size)] for k in range(i % 4)],
        "colours": {"first": colour[(i + 1) % len(colour)], "second": colour[(i + 2) % len(colour)]},
    } for i in range(12)]


for avsc in sorted((ROOT / "schemas").glob("*.avsc")):
    raw = json.loads(avsc.read_text())
    schema = parse_schema(raw)
    values = records(raw)
    name = avsc.stem
    # The sync marker is usually random. With this one the files are always the same.
    with open(OUT / f"{name}.avro", "wb") as out:
        writer(out, schema, values, sync_marker=name.encode().ljust(16, b"-"), metadata={"written.by": "fastavro"})
    if name == "reordered":
        with open(OUT / f"{name}.bin", "wb") as out:
            for value in values:
                schemaless_writer(out, schema, value)
        with open(OUT / f"{name}.json", "w") as out:
            json_writer(out, schema, values)
