# Defaults in evolving schemas

When an older writer omits a field, Avro can supply its default from the
reader schema. Schema derivation now converts values at each level of a
record, array or map. For example, a `LocalDate` becomes a signed 32-bit
epoch day, `Byte` and `Short` become Avro ints, and byte collections with
a bytes schema stay binary. Dates outside that range fail during derivation.
Temporal defaults include `LocalDate`, `Instant`, `LocalTime`, `LocalDateTime`,
`OffsetDateTime`, `java.sql.Date` and `java.sql.Timestamp`. Check the
[field units and range limits](logical-types.md) before registering a reader schema.

Derived record defaults use the Avro field names and skip transient fields.
Nested values respect explicit `SchemaFor` default converters, derived enum
symbols and [decimal storage](decimal-defaults.md). An enum case with fields
cannot be represented by a symbol.

Tuple elements and Cats non-empty collections use their child converters too.
For wrapper types and stable optional union order, see the
[5.x migration guide](codec-migration.md#defaults-and-custom-codecs).

A derived schema with a small `Long` or a `Float` default could compare
unequal to a schema parsed from its own JSON. That made binary readers
take the schema resolution path even when the fields matched. Derived
record fields now use the same numeric representation as Avro's JSON
parser, including inside collection defaults. Union selection still uses
the original Scala type. No data migration is needed.

## Upgrading from 5.4.0

Check tuple defaults that contain a sealed trait. Suppose `Card(id)` and
`Cash(id)` implement `Pay` and the union lists `Card` first. For
`payment: (Pay, Int) = (Cash(2), 7)`, 5.4.0 could publish a default that
Avro would read as `(Card(2), 7)` when the field was missing. Derivation now
raises `AvroTypeException` at startup. Choose a default Avro can distinguish,
or put `@AvroNoDefault` on `payment` if all writers supply it.

An `@AvroFixed` annotation directly on an option with a default, such as
`@AvroFixed(4) note: Option[String] = Some("abcd")`, can also fail during
derivation. Version 5.4.0 could derive this layout but could not encode the
option. Use an optional field whose element has its own fixed schema.

## Upgrading from 5.3.0

**Schema derivation can now fail at startup even if every writer supplies
the field.** In the six cases below, 5.3.0 could write and read present
values. When a writer omitted the field, its default either failed or
produced the wrong value. The new derivation raises `AvroTypeException`
before the broken default can be published.

| Field and default | What happened when the field was missing in 5.3.0 |
| --- | --- |
| `pay: Pay = Card(1)`, where `@AvroName("ZCard")` puts `Card(amount)` after `Cash(count)` | Avro tried to build `Cash` and could not find `count`. |
| `pay: Option[Pay] = Some(Card(1))` with the same order | Avro skipped null and failed on the missing `count`. |
| `settings: Settings = Settings(None)`, where `Settings(xs: Option[List[Int]] = Some(List(1)))` | The array branch came first and the value became `Settings(Some(Nil))`. |
| `colors: Colors = Colors(None)`, where `Colors(t: Option[Tone] = Some(High))` | The nested default became `Colors(Some(High))`. |
| `text: Either[Tone, String] = Right("x")` with an enum on the left | Avro tried to read the default as an enum symbol. |
| `item: Either[Inner, Named] = Right(Named("n"))` with two records | Avro tried to build `Inner` and could not find its required field `a`. |

If every writer supplies the field, put `@AvroNoDefault` on the **outer
field**. This keeps the Scala constructor default. For all six cases above,
it preserves the 5.3.0 union order and binary bytes. The Avro field loses
its default, so check schema registry compatibility before publishing.

```scala
case class Invoice(id: Int, @AvroNoDefault pay: Option[Pay] = Some(Card(1)))
```

If older writers omit the field, choose a default that resolves to the
intended branch or supply a compatible reader schema. Test it against
old data. Reordering a union changes its binary indices.

## Union defaults and compatibility

The binary format includes a union index. A schema default is an untagged
JSON value. For example, both `Left(7)` and `Right(7L)` in an
`Either[Int, Long]` would be written as the JSON number `7`. Avro 1.12.2
would select the int branch for both. The numeric `Right` and optional
`Some(Right(7))` examples below already failed schema derivation in 5.3.0.

| Scala field and default | Result |
| --- | --- |
| `Either[String, Int] = Right(7)` | Avro skips the string branch and supplies the int. |
| `Option[Either[String, Int]] = Some(Right(7))` | The union keeps its null, string and int branches in that order. |
| `Either[Int, Long] = Right(7L)` | Schema derivation throws `AvroTypeException` because the default would change sides. |
| `Either[String, List[Byte]] = Right(List(1.toByte))` | Derivation fails because both strings and bytes have textual JSON defaults. |

Nested records and collection elements share a schema. For a JSON object in
a union of records, Avro 1.12.2 always selects the first record branch.
If the object lacks a required field, the read fails. If the fields match,
the read can silently return the wrong subtype.

Avro can also interpret a nested `None` as an empty collection when the array
or map branch precedes null. Derivation rejects these defaults when the
branch order is already fixed. It preserves the binary tags of existing
optional records, including records renamed with `@AvroName`.

Consumers that require first-branch defaults need a compatible schema even
when Avro 1.12.2 can resolve a later branch.

## Derivation and runtime limits

- Java serialization of a derived record or record-union `SchemaFor` stores
  the completed schema and its defaults. Derive a fresh instance when
  composing new defaults that need Scala annotations or child converters.
- The built-in `Option[Byte]` and `Option[Short]` codecs now write `Some`
  using the Avro `int` branch in either union order. The schema and the
  encoding of `None` are unchanged. Custom encoders still choose their
  own representation. The same int encoding works for a narrow alternative
  of an [`Either`](tuples-and-either.md#choosing-an-either-branch), including
  inside an outer `Option`.
- A transient field receives `None` by default. For a non-optional field,
  use `@AvroTransient(useDefault = true)` and supply a Scala default.
