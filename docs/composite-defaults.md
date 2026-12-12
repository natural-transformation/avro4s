# Defaults in evolving schemas

When an older writer omits a field, Avro can supply its default from the
reader schema. Schema derivation now converts values at each level of a
record, array or map. For example, a `LocalDate` becomes a signed 32-bit
epoch day, `Byte` and `Short` become Avro ints, and byte collections with
a bytes schema stay binary. Dates outside that range fail during derivation.

Derived record defaults use the Avro field names and skip transient fields.
Nested values respect explicit `SchemaFor` default converters, derived enum
symbols and [decimal storage](decimal-defaults.md). An enum case with fields
cannot be represented by a symbol.

## Union defaults and compatibility

The binary format includes a union index. A schema default is an untagged
JSON value. For example, both `Left(7)` and `Right(7L)` in an
`Either[Int, Long]` would be written as the JSON number `7`. Avro 1.12.2
would select the int branch for both.

| Scala field and default | Result |
| --- | --- |
| `Either[String, Int] = Right(7)` | Avro skips the string branch and supplies the int. |
| `Option[Either[String, Int]] = Some(Right(7))` | The union keeps its null, string and int branches in that order. |
| `Either[Int, Long] = Right(7L)` | Schema derivation throws `AvroTypeException` because the default would change sides. |
| `Either[String, List[Byte]] = Right(List(1.toByte))` | Derivation fails because both strings and bytes have textual JSON defaults. |

Nested records and collection elements share a schema. Avro 1.12.2 tries
the first record branch even when another record has the same fields.
It can also interpret a nested `None` as an empty collection when the array
or map branch precedes null. Derivation rejects these defaults when the
branch order is already fixed. It preserves the binary tags of existing
optional records, including records renamed with `@AvroName`.

Use a distinguishable default or model the alternatives explicitly when
old data needs a schema default. Consumers that require first-branch
defaults also need a compatible schema. If every writer supplies the field,
`@AvroNoDefault` keeps the Scala constructor default while omitting it from
the Avro field. Avro then cannot use that default to fill a missing field.

```scala
case class Reading(@AvroNoDefault value: Either[Int, Long] = Right(7L))
```

The tests exercise older writers with a reader schema parsed from JSON.
They also check both sides of an `Either` against explicit Avro wire indices.
