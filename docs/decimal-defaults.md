# Decimal defaults in reader schemas

When a writer omits a decimal field, Avro supplies the default from the reader
schema. A decimal stored as bytes or fixed needs the signed, big-endian bytes of
its unscaled integer. For example, the default for zero at scale 2 is the byte
`0x00`. The old default was the text `"0"`, whose byte `0x30` means 0.48.

Derived defaults now use the same scale, half-up rounding, precision checks and
fixed-width padding as the decimal encoder. A value that exceeds the precision
fails at schema derivation. String-backed decimals keep their text. Explicit
default converters supplied through `SchemaFor` still take precedence.

This changes generated schemas, including their JSON defaults. Compare the
new schema with any registered reader schema before deploying it. Existing
schema files retain their original meaning. Use the original writer schema
for stored data and a corrected reader schema for missing fields. A decimal
already written as a field value needs no migration.
