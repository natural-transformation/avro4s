# Tuple and Either schema compatibility

## Tuple field order

Tuple2 through Tuple5 encoders prepare element `_1` with field `_1`'s schema,
element `_2` with field `_2`'s schema, and so on. They no longer assume that a
schema lists those fields in tuple order. Generic records and binary, JSON and
container output therefore agree when fields are reordered, even when elements
have different or schema-sensitive representations.

**Upgrade warning.** With a custom reordered schema, 5.3.0 could silently
write a decimal using the other element's scale. For example, with `_2`
(scale 4) before `_1` (scale 2), writing `(1.23, 4.5678)` produced bytes
that decode as `(123.00, 0.0457)`. The fix corrects new writes. Reading
the old bytes cannot restore lost precision. Check affected records against
the original source before rewriting them.

Element codecs still prepare and run in tuple order. Reordered schemas use the
generic writer, which emits fields in schema order after encoding the elements.
The existing direct path for ordinary tuple schemas is unchanged. If a named
field is absent, preparation keeps the old positional fallback: an unused optional
tuple can still write `None`, and an actual tuple value fails when it is put into
the record. This preserves the existing failure timing for malformed schemas.

## Choosing an Either branch

The built-in decoders recognize Avro's physical representation of a
logical value, including a decimal stored as bytes or fixed, a date
stored as an int and a timestamp stored as a long. Avro distinguishes
fixed values by full name. A byte collection uses the bytes branch.
With a custom string schema, a string stored as UTF-8 bytes or fixed
stays distinct from a UUID encoded as text.
For raw `Array[Byte]` input, a matching bytes alternative takes priority
over an Avro array. Without a bytes alternative, the collection decoder
can still read the array element by element.

An exact numeric match takes priority over a built-in widening conversion.
For example, the bytes `02 0e` for `Either[Long, Int]` mean `Right(7)`.
Earlier versions could return `Left(7L)`. A written decimal or date could
also be replaced by a Scala field default if no guard recognized it.
Re-read the original bytes with the corrected decoder if you depended on
these values. Check data re-encoded by an older reader against the source.

The built-in `Byte` and `Short` encoders now use a boxed `Integer` inside
an `Either`, including under `Option`. Avro requires distinct alternatives.
For example, the default schema for `Either[Short, Int]` would have two int
branches and is invalid. The built-in codecs can still select a plain int
opposite a plain long in either order. If a custom schema gives a narrow
value a long branch, supply matching codecs and a guard for that representation.
The built-in writer cannot use the other side's date or time as its int branch.
Schema defaults still have no union tag. See [composite defaults](composite-defaults.md).

## A sealed-record union on Either's right side

Two named alternatives retain the 5.x positional contract. Branch zero
prepares Left and branch one prepares Right. For scalar alternatives,
including numbers, times, booleans and text, the built-in codecs recognize
a reversed order when both representations identify the opposite branch.
For example, a date uses the int branch beside a double. One exact match
and a plain numeric promotion can also identify the sides when the original
order cannot work. For `Either[Double, Long]` with `[int, double]`, the
double goes to Left and the int widens to Right. If both sides can widen
in the supplied order, that order wins. Custom left guards retain precedence.

With two records of the same shape, a reversed schema can silently exchange
Left and Right. Strict decoding cannot infer which side the writer intended.
For external unions with distinct named branches, the next 5.x release offers
[`EitherCodec.byName`](codec-migration.md#either-and-existing-data).
Check the producer of historical messages before switching.

For more than two branches, branch zero must be a single non-null Left.
A derived sealed-record union on the right consumes the remaining record
branches. Their order may change because alternatives are matched by full Avro
name. The derived codec retains this behavior through `Encoder.contramap`,
`Decoder.map` and `Decoder.strict`.

For example, if `Shape` is a sealed trait of case classes, both
`Either[String, Shape]` and `Option[Either[String, Shape]]` work.
With `Either[Option[Rejected], Shape]`, flattening an optional record
puts `null` and `Rejected` before the shape records. The union does not
identify where Left ends, so encoders and decoders reject this layout
at preparation with `Avro4sConfigurationException`.

Extra primitive branches, an ordinary scalar/record right codec, and ambiguous
left-union layouts remain unsupported. No type is guessed from available branch
values, and existing custom codecs do not acquire a new SchemaFor requirement.
The new Either support adds no wrapper record and preserves the existing
two-branch encoding.

## Java enums in Either data

Legacy Avro-generated Java enums expose their Avro schema as `SCHEMA$` without
implementing `GenericEnumSymbol`. The generic branch guard now obtains that
schema through Avro's SpecificData and compares its full name. The element decoder
can then apply its existing symbol-name rules, including reserved Java words such
as `default$` when `EnumCodec(EnumMapping.ByName)` is used.

Two enum schemas sharing symbol text remain distinct. An unrelated enum is not
assigned to Left merely because its constant name is known there. Plain Java
enums without a declared Avro schema remain unmatched, since they do not carry
an unambiguous Avro branch identity. Existing GenericContainer matching retains
precedence, and enum mapping defaults are unchanged.
