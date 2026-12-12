# Decimal defaults in reader schemas

When a writer omits a decimal field, Avro supplies the default from the reader
schema. A decimal stored as bytes or fixed needs the signed, big-endian bytes of
its unscaled integer. For example, the default for zero at scale 2 is the byte
`0x00`. The old default was the text `"0"`, whose byte `0x30` means 0.48.

For `BigDecimal` and `Option[BigDecimal]` fields, derived defaults use the
decimal encoder's scale, half-up rounding, precision checks and fixed-width
padding. String-backed decimals keep their text. Explicit default converters
supplied through `SchemaFor` still take precedence. Decimals inside a default
case class or sealed-trait value require the separate
[composite default support](https://github.com/natural-transformation/avro4s/pull/31).

**Upgrade warning.** A default that exceeds the declared precision after
rounding now fails when deriving the schema, even if a writer always supplies
the field. For example, `ScalePrecision(2, 8)` supports up to `999999.99`.
Change the default or choose a compatible precision and check existing schemas.
Use `@AvroNoDefault` only if readers can require the field to be present.

This changes generated JSON defaults. An optional decimal with a nonempty
default puts the decimal branch first, which can change binary union indices.
Non-decimal fixed fields retain their existing branch order. Compare the
new schema with any registered reader schema before deploying it. Existing
schema files retain their original meaning. Use the original writer schema
for stored data and a corrected reader schema for missing fields. A decimal
already written as a field value needs no migration.
