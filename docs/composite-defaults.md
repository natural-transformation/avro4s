# Defaults in evolving schemas

Schema derivation converts a Scala default to the representation Avro expects
at each level. A date becomes an epoch day and a byte or short becomes an int.
Byte collections encoded as Avro bytes stay binary. Map values, array elements
and record fields keep their Scala types until the corresponding schema is known.

An `Either` field keeps the original left/right branch order, including for a
`Right` default. The project uses Avro 1.12, which accepts a default matching
a later union branch. Consumers that require a default to match the first
branch should omit the schema default with `@AvroNoDefault` or supply their
own schema. Reordering the branches would change how the existing codecs
prepare their two children.

The regression tests read older binary records with a parsed copy of the new
schema and check that both sides of an `Either` can still be written and read.
