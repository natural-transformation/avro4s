# Enum payloads and renamed defaults

Avro symbols cannot carry per-value fields. A derived encoder now rejects
an enum case such as `Disc(radius: Int)` when it is written or used as a
schema default. Previously two different radii produced identical bytes.
Use a sealed trait of case classes encoded as a union of records for that data.
Already discarded payloads cannot be reconstructed. Singleton cases, including
those with constant arguments to their parent enum, keep their symbols.

For derived Scala enum schemas the field default, optional field default and
`@AvroEnumDefault` now follow the derived symbol after renaming and ordering.
5.x still uses positional matching for derived codecs. The next-major change
to name-based matching remains separate because it changes how existing data
is interpreted. See the README's old-data guidance before enabling
`EnumCodec(EnumMapping.ByName)`.
