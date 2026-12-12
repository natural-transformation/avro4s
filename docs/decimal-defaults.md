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

## Binary compatibility with 5.3.0

The corrected JSON default preserves the existing union order. For an
optional decimal with a `Some` default, derived bytes and fixed schemas
keep `null` first. String-backed decimals keep `string` first. Custom
nullable binary decimal schemas keep their declared branch order.
Avro 1.12 can resolve a default that matches a later union branch.

This matters for raw binary streams and the default Kafka `GenericSerde`.
Both versions can use their locally derived schemas for these fields.
Reordering the branches would change the binary tags and could silently
decode an amount as `None`.

Compare the generated defaults with registered reader schemas before deploying.
Existing schemas retain their original defaults. Use the original writer schema
and a corrected reader schema when reading older records that lack the field.
Previously stored decimal values need no rewrite.
