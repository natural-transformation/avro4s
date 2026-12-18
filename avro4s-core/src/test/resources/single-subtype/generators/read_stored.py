# Prints what fastavro reads in the files of a directory. See ../README.md.
import json, pathlib, sys
from fastavro import parse_schema, reader, schemaless_reader

for path in sorted(pathlib.Path(sys.argv[1]).glob("*.avsc")):
    schema = parse_schema(json.loads(path.read_text()))
    with open(path.with_suffix(".avro"), "rb") as file:
        stored = list(reader(file))
    raw = path.with_suffix(".bin")
    with open(raw, "rb") as file:
        # A bare empty record has no bytes, so read as many records as the data file has.
        values = [schemaless_reader(file, schema, None) for _ in stored]
        assert file.tell() == raw.stat().st_size, f"{path.stem}: bytes left over"
    assert values == stored, f"{path.stem}: {values} and {stored}"
    for value in stored:
        print(f"{path.stem}: {json.dumps(value)}")
