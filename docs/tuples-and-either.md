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
