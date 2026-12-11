# Enum fixtures

Files for `EnumFixtureTest`, written by programs that are not the code under test.

| Path | What | Made by |
| --- | --- | --- |
| `schemas/*.avsc` | Six schemas of `Shirt` (in `src/test/scala/.../enums/Shirt.scala`). Only their enum symbols differ | hand |
| `external/*` | A data file for each schema, and one binary and one JSON stream | fastavro 1.12.2, with `generators/write_external.py` |
| `released/*` | A data file and a binary stream for each schema but `shrunk`, and one JSON stream | avro4s 5.3.0, with `generators/WriteReleased.scala.txt` |
| `stored.txt` | Which symbols are in the data files | fastavro 1.12.2, with `generators/read_stored.py` |
| `read-by-released.txt` | What the derived codecs read in the data files | avro4s 5.3.0, with `generators/WriteReleased.scala.txt` |

fastavro is an implementation of Avro in Python. It shares no code with the Avro library for Java,
which avro4s uses. The versions 5.0.13, 5.1.0, 5.2.0, 5.2.1 and 5.3.0 of avro4s were compared on 11
December 2026. They write the same bytes and read the same values, so there are files of one only. (That
is not so for a Scala 3 enum with annotations on its cases: the versions before 5.2.1 ignore them.)

The schemas:

| Schema | Symbols |
| --- | --- |
| `derived` | Those of the classes, in the order that avro4s derives |
| `reordered` | The same, in another order |
| `renamed` | All in other letters: `SMALL` for `Small` |
| `mixed` | Some in other letters |
| `grown` | One more in each enum, in front or in the middle |
| `shrunk` | One less in each enum |

To make them again, in this order, from the root of the repository:

1. `write_external.py`, with the Python of the pinned nixpkgs:

   ```bash
   nix shell --impure --expr '(builtins.getFlake "git+file://${toString ./.}").inputs.nixpkgs.legacyPackages.${builtins.currentSystem}.python3.withPackages (p: [ p.fastavro ])' --command python3 avro4s-core/src/test/resources/enums/generators/write_external.py
   ```

2. `WriteReleased.scala.txt`, in an empty sbt project with Scala 3.3.9, the option `-Yretain-trees` and the dependency
   `"com.natural-transformation" %% "avro4s-core" % "5.3.0"`. Copy it there as `WriteReleased.scala`, together with
   `Shirt.scala`, and run `com.sksamuel.avro4s.enums.writeReleased` with the path of this directory.
3. `read_stored.py`, like the first.

The data files of avro4s have a random sync marker, so those differ each time.
