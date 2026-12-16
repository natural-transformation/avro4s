# Enum payloads and renamed defaults

Avro symbols cannot carry per-value fields. A Scala 3 enum with a case
such as `Disc(radius: Int)` still derives an Avro enum schema. Writing
that case now throws `Avro4sEncodingException`. If every case carries
fields, every write fails. Using a case with fields as a record field
default fails during schema derivation.

In 5.3.0 two different radii produced identical bytes.
Use a sealed trait of case classes encoded as a union of records for that data.
Already discarded payloads cannot be reconstructed. Singleton cases, including
those with constant arguments to their parent enum, keep their symbols.

In the next 5.x release, an explicit `@AvroUnion` on a Scala enum lets the
derived schema and codecs represent the cases as records. This changes the
wire format. Use a distinct writer schema and migrate the old records separately.
Parameterless cases also belong to the enum's namespace. For example,
`Geometry.Unknown` and `Status.Unknown` have distinct record names even
in the same package. An explicit `@AvroNamespace` takes precedence.

```scala
import com.sksamuel.avro4s.*

@AvroUnion enum Geometry {
  case Circle(radius: Int)
  case Square(side: Int)
  case Unknown
}
```

For derived Scala enum schemas the field default, optional field default and
`@AvroEnumDefault` now follow the derived symbol after renaming and ordering.
For example, a case named `Dark` with `@AvroName("DARK")` now supplies
`"DARK"` when an older record lacks the field. The corrected schema JSON
may require a new version in your schema registry. Changing only the default
preserves the binary encoding, union order and Avro parsing fingerprint.
[Avro's parsing canonical form](https://avro.apache.org/docs/1.12.0/specification/#parsing-canonical-form-for-schemas)
excludes defaults.

5.x still uses positional matching for derived codecs. The next-major change
to name-based matching remains separate because it changes how existing data
is interpreted. See the [old-data guidance](../README.md#old-enum-data) before enabling
`EnumCodec(EnumMapping.ByName)`.

## Java serialization

The functions returned by `encode(schema)` and `decode(schema)` for a derived
enum or an explicit `EnumCodec` can be serialized with their codec and schema.
They rebuild their lookup tables on deserialization. Direct enum readers
also reconstruct their shared Avro symbols. Custom codecs still need to be
serializable. Recreate prepared functions when upgrading avro4s versions.
