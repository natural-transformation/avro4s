# Fixtures of a sealed trait with one record subtype

Files for `SingleSubtypeLayoutTest`, written by programs that are not the code under test. Version
5.1.0 derived a one-branch union for such a trait, and 5.2.0 and later derive the bare record. See
[Upgrading from 5.1.0 or earlier](../../../../../docs/codec-migration.md#upgrading-from-510-or-earlier).

| Path | What | Made by |
| --- | --- | --- |
| `5.1.0/*`, `5.5.0/*` | Per value: the derived schema, a raw binary stream, a JSON stream and a data file | that version of avro4s, with `generators/WriteReleased.scala.txt` |
| `external/<version>/*` | The same values as a data file and a JSON stream, with the schemas of that version | fastavro 1.12.2, with `generators/write_external.py` |
| `stored.txt` | The values in the files of avro4s | fastavro 1.12.2, with `generators/read_stored.py` |
| `read-by-5.1.0.txt` | What 5.1.0 reads with its derived codecs: its own files, and those of 5.5.0 after a rollback | avro4s 5.1.0, with `generators/ReadReleased.scala.txt` |

The types and the values are in `src/test/scala/com/sksamuel/avro4s/codecs/SingleSubtypeModel.scala`:

| Name | Value |
| --- | --- |
| `event` | Two top-level events |
| `list`, `map` | Events in a top-level collection |
| `envelope` | Two records with an event and a field after it |
| `batch` | A record with a list, a map and a field after them |
| `only` | Two empty records. The bare record has no bytes, so `5.5.0/only.bin` and `5.5.0/only.json` are empty |

There are no files for `Option` and `Either`: 5.1.0 derived their schemas, but failed to encode them.
There are none for Kafka either: the build of 5.1.0 left that module out. The Kafka tests use the bytes of `event` and `only`.

To make them again, in this order, from the root of the repository:

1. `WriteReleased.scala.txt`, in an empty sbt project with Scala 3.3.9, the option `-Yretain-trees` and the dependency
   `"com.natural-transformation" %% "avro4s-core" % "5.1.0"`. Copy it there as `WriteReleased.scala`, together with
   `SingleSubtypeModel.scala`, and run `com.sksamuel.avro4s.codecs.WriteReleased` with the path of the `5.1.0` directory here.
   Then the same with `5.5.0`. The files here were made on Java 21.0.13 with Avro 1.11.4 and 1.12.2, the versions that
   these two releases depend on, by calling the Scala compiler with the same class path.
2. `write_external.py`, with the Python of the pinned nixpkgs. It also checks that fastavro writes the raw bytes of avro4s.

   ```bash
   nix shell --impure --expr '(builtins.getFlake "git+file://${toString ./.}").inputs.nixpkgs.legacyPackages.${builtins.currentSystem}.python3.withPackages (p: [ p.fastavro ])' --command python3 avro4s-core/src/test/resources/single-subtype/generators/write_external.py
   ```

3. `read_stored.py`, with the same Python and the path of `5.1.0`, or of `5.5.0`. The output is the same for both, and is `stored.txt`.

4. `ReadReleased.scala.txt`, in the project of step 1 for `5.1.0`, with the paths of the `5.1.0` and the `5.5.0` directory.
   The output is `read-by-5.1.0.txt`.

The data files of avro4s have a random sync marker, so those differ each time.

`SingleSubtypeLayoutTest` checks that the current codecs write the bytes of `5.1.0` when its schema is supplied. On 19
December 2026 that output was also written to files, with the data files, and read with step 3 and step 4: fastavro and
avro4s 5.1.0 read the same values as in the files of 5.1.0.
