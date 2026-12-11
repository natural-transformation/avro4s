# Tuple and Either schema compatibility

## Tuple field order

Tuple2 through Tuple5 encoders prepare element `_1` with field `_1`'s schema,
element `_2` with field `_2`'s schema, and so on. They no longer assume that a
schema lists those fields in tuple order. Generic records and binary, JSON and
container output therefore agree when fields are reordered, even when elements
have different or schema-sensitive representations.

Element codecs still prepare and run in tuple order. Reordered schemas use the
generic writer, which emits fields in schema order after encoding the elements.
The existing direct path for ordinary tuple schemas is unchanged. If a named
field is absent, preparation keeps the old positional fallback: an unused optional
tuple can still write `None`, and an actual tuple value fails when it is put into
the record. This preserves the existing failure timing for malformed schemas.

## A sealed-record union on Either's right side

The existing two-branch contract remains positional: branch zero prepares Left
and branch one prepares Right. Existing public two-branch schema helpers keep
that validation. The normal guard precedence remains Left before Right.

For more than two branches, a built-in derived sealed-record union codec on the
right can consume the remaining record branches as a union. Branch zero remains
Left. The right branch order may change, since its alternatives are matched by
full Avro name. This extension also survives `Encoder.contramap` and `Decoder.map`
wrappers around that derived codec.

Extra primitive branches, an ordinary scalar/record right codec, and ambiguous
left-union layouts remain unsupported. No type is guessed from available branch
values, and existing custom codecs do not acquire a new SchemaFor requirement.
This adds no wrapper record and changes no derived schema or existing wire bytes.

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
