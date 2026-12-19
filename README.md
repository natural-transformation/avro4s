# Avro4s Fork

This repository is an actively maintained fork of the original [avro4s](https://github.com/sksamuel/avro4s). Our fork focuses on supporting modern requirements—namely **Java 21+** (tested on 21 and 25), **Scala 3**, and **Nix**—and may include changes that are not backward compatible with earlier Java or Scala versions.

## Disclaimer
You are free to copy any features or improvements from this fork back into the original avro4s project. Please note that this repository is optimized for our own production needs, so it may diverge substantially from the original.

## Why This Fork?
We created this fork to meet specific enterprise and client requirements that demand:
1. **Java 21+ Support** (production-ready; tested on Java 21 and 25)
2. **Scala 3 Support** (production-ready)
3. **Nix Support** for reproducible builds and environments

These updates may introduce breaking changes for projects using older Java or Scala versions.

## Usage

Upgrading from 5.3.0? Check the [5.4.0 release notes](docs/RELEASE_NOTES_5.4.0.md)
for changes to schema defaults, mapped fields, timestamps and buffer handling.

Upgrading to 5.5.0 or later? See the [codec migration guide](docs/codec-migration.md)
before changing union order, decimal scales or field defaults.

Upgrading from **5.1.0 or earlier** with stored data? A sealed trait with one record subtype has
another layout since 5.2.0, and old bytes can be misread without an error. See
[how to read and keep the old layout](docs/codec-migration.md#upgrading-from-510-or-earlier).

To integrate Avro4s Fork into your Scala project, add the following dependency to your build.sbt:

```scala
libraryDependencies += "com.natural-transformation" %% "avro4s-core" % "5.4.0"
```

If you need to work with [cats](https://github.com/typelevel/cats), you also need to add `avro4s-cats` to your dependencies:

```scala
libraryDependencies += "com.natural-transformation" %% "avro4s-cats" % "5.4.0"
```

For a Kafka `Serde` built on avro4s (`GenericSerde`, without Confluent schema registry integration), add `avro4s-kafka`:

```scala
libraryDependencies += "com.natural-transformation" %% "avro4s-kafka" % "5.4.0"
```

### Example

**Upgrading from 5.3.0 with `ByteBuffer` inputs.** Binary, JSON and data-file streams
created with `.from(buffer)` now read from the buffer's position up to its limit, including
for heap buffers and slices. Call `buffer.flip()` after filling it with `put` and before
reading. A full, unflipped buffer gives an empty binary stream without an error.
Reading through this overload leaves the position unchanged. See
[buffer ownership and stream compatibility](docs/stream-codecs.md).

```scala
import com.sksamuel.avro4s._
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import org.apache.avro.Schema
import org.apache.avro.util.ByteBufferInputStream
import scala.jdk.CollectionConverters.SeqHasAsJava
import scala.util.Using

object AvroUtil {

  def toBin[T: Encoder: SchemaFor](o: T): Array[Byte] =
    Using.resource(new ByteArrayOutputStream) { output =>
      Using.resource(AvroOutputStream.binary[T].to(output).build()) { avro =>
        avro.write(o)
      }
      output.toByteArray
    }

  def fromBin[T: Decoder: SchemaFor](bytes: Array[Byte], writerSchema: Schema): T =
    Using.resource(
      AvroInputStream.binary[T].from(bytes).build(writerSchema, SchemaFor[T].schema)
    ) { is =>
      is.iterator.next() // can throw
    }

  def fromBin[T: Decoder: SchemaFor](bytes: Array[Byte]): T =
    Using.resource(
      AvroInputStream.binary[T].from(bytes).build(SchemaFor[T].schema, SchemaFor[T].schema)
    ) { is =>
      is.iterator.next() // can throw
    }

  def writeByteBuffer[T: Encoder: SchemaFor](o: T, buf: ByteBuffer): Unit =
    Using.resource(AvroOutputStream.binary[T].to(new ByteBufferBackedOutputStream(buf)).build()) { avro =>
      avro.write(o) // can throw
    }

  def readByteBuffer[T: Decoder: SchemaFor](buf: ByteBuffer, writerSchema: Schema): T =
    Using.resource(
      AvroInputStream
        .binary[T]
        .from(new ByteBufferInputStream(List(buf).asJava))
        .build(writerSchema, SchemaFor[T].schema)
    ) { is =>
      is.iterator.next() // can throw
    }

  private class ByteBufferBackedOutputStream(buf: ByteBuffer) extends OutputStream {
    def write(b: Int): Unit =
      buf.put(b.toByte) // can throw

    override def write(bytes: Array[Byte], off: Int, len: Int): Unit =
      buf.put(bytes, off, len) // can throw

  }

}
```

```scala
import cats.data.{NonEmptyList, Validated, ValidatedNel}
import com.sksamuel.avro4s.SchemaFor
import com.sksamuel.avro4s.cats.{given, _}
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike

class AvroUtilSpec extends AnyWordSpecLike with Matchers {

  "AvroUtil" should {
    "serialize and deserialize a case class with a Validated field" in {
      case class CatsValidatedTest(f1: Validated[String, Int], f2: Validated[String, Long])

      val schemaFor: SchemaFor[CatsValidatedTest] = summon[SchemaFor[CatsValidatedTest]]
      println(s"schema for CatsValidatedTest is ${schemaFor.schema.toString(true)}")

      val serialized    = AvroUtil.toBin(CatsValidatedTest(Validated.Invalid("error1"), Validated.Valid(1L)))
      val derserialized = AvroUtil.fromBin[CatsValidatedTest](serialized)

      derserialized shouldEqual CatsValidatedTest(Validated.Invalid("error1"), Validated.Valid(1L))

    }

    "serialize and deserialize a case class with a ValidatedNel field" in {
      case class CatsValidatedNelTest(errorsOrNum: ValidatedNel[String, Int])
      val schemaFor: SchemaFor[CatsValidatedNelTest] = summon[SchemaFor[CatsValidatedNelTest]]
      println(s"schema for CatsValidatedNelTest is ${schemaFor.schema.toString(true)}")

      val serialized    = AvroUtil.toBin(CatsValidatedNelTest(Validated.Invalid(NonEmptyList.one("error1"))))
      val derserialized = AvroUtil.fromBin[CatsValidatedNelTest](serialized)

      derserialized shouldEqual CatsValidatedNelTest(Validated.Invalid(NonEmptyList.one("error1")))

    }
  }

}

```
### Schema evolution

**Keep the writer schema for raw binary and Kafka messages.** Changing a Scala
default from `None` to `Some(1)` can reverse an optional field's union indices.
Reading old bytes with only the new schema can silently change that field and
the fields after it. Use [the historical writer schema](docs/codec-migration.md#kafka-and-raw-binary)
for each version, including when both Scala types are identical.

To read data written with an older or newer version of a case class, give the input stream the
reader schema. Values are then resolved with Avro's own schema resolution rules: added fields take
their defaults, removed fields are skipped, `@AvroAlias` on a field matches the old field name,
and numeric types are promoted.

```scala
// data files carry the writer schema
AvroInputStream.data[PersonV2].from(bytes).buildWithReaderSchema(AvroSchema[PersonV2])

// binary and json need the writer schema too
AvroInputStream.binary[PersonV2].from(bytes).build(writerSchema, AvroSchema[PersonV2])
AvroInputStream.json[PersonV2].from(bytes).build(writerSchema, AvroSchema[PersonV2])
```

**Avro 1.12.2 warning.** Adding a defaulted field to records inside a list can cause
an `EOFException` on valid binary input or near the end of a data-file block. Numeric
promotions and other changes to arrays or maps can trigger the same check. See the
[writer-schema workarounds](docs/array-promotion.md), including the steps for avro4s 5.3.0.

If a class was renamed or moved to another namespace, annotate it with
`@AvroAlias("old.namespace.OldName")`. Without that, Avro ignores the aliases of its fields, and they
take their defaults.

With a reader schema, an added `Option` field needs `= None`, because Avro knows only the defaults in
the schema. Binary, JSON and data-file streams now fail at construction when the reader would
change a known time unit, timestamp unit or decimal scale, or confuse decimal bytes with text.

**Upgrade warning.** The default `LocalDateTime` encoding uses signed nanoseconds. Writes outside
the range from 1677-09-21 to 2262-04-11 now throw `ArithmeticException`. Both boundary dates
are partial days. Check sentinel dates such as year 9999 before upgrading. A custom
[`timestamp-micros` schema](docs/logical-types.md) extends the range. Coordinate the switch
on both sides of raw binary and Kafka streams. Previously wrapped dates cannot be recovered
from the stored value alone.

Check [decimal defaults](docs/decimal-defaults.md) before upgrading a reader schema.
A default that exceeds its precision after rounding now fails during schema derivation.

**Damaged data files.** If a damaged record prevents locating the next one, `tryIterator`
reports the failure and then one `SkippedDataFileRecordsException` if records remain in
that block. Reading resumes at the next block. With `iterator`, catch each exception to continue.
See [data-file recovery](docs/data-file-recovery.md) for terminal errors and truncation limits.

See [decoder compatibility](docs/decoder-compatibility.md) for opt-in removal of trailing
NULs from FIXED strings with `ZeroPaddedStringDecoder` and the new
`Avro4sDecodingException` errors for unsupported text inputs.

See [tuple and Either compatibility](docs/tuples-and-either.md) for reordered tuple fields,
the 5.3.0 decimal warning, and how to use a union of records on the right of `Either`.

`AvroInputStream.data[T].from(bytes).build` without a schema, and decoding a `GenericRecord`
directly, match fields by name and then by `@AvroAlias`. A field missing from the data takes its
Scala default, or `None` for an `Option`; otherwise decoding fails with an error naming the field.
Timestamps and decimals are read in the unit and type they were written in. A data file's header
is enough to read `LocalDateTime` and `LocalTime`. An enum whose symbols have changed still needs
a reader schema unless it is [matched by name](#enums). These paths do not apply the other Avro
resolution rules, such as enum defaults.

### Enums

A sealed trait of case objects and a Scala 3 enum both derive an Avro enum schema.

**Upgrade warning.** Writing a case with per-value fields now throws `Avro4sEncodingException`.
Version 5.3.0 wrote only the symbol and silently discarded those fields. Use a sealed trait of
case classes to preserve them. See [enum payloads and renamed defaults](docs/enum-safety.md).

The codecs that avro4s 5.x derives match symbols **by position**. The first symbol of the schema
stands for the first case, whatever its name. With a schema that has the symbols in another order than
the derived schema, or new symbols among them, values are read and written as other values, without an
error.

To match the symbols by name, as Avro does, add a codec to the companion object:

```scala
enum Size { case Small, Large }

object Size {
  given Codec[Size] = EnumCodec(EnumMapping.ByName)
}
```

Then a symbol stands for the case with that name (its `@AvroName`, if it has one) or with that
`@AvroAlias`. A symbol without a case is an error, or the default value of the field that it is in. (If
the schema has no symbol for any of the cases, it is always an error.) A case without a symbol cannot be
written.

- If avro4s has already written data with this enum, [find out](#old-enum-data) first if it has to be
  converted. Data with wrong symbols is read as other values, without an error.
- If other programs with avro4s read or write the same data, change all of them at the same time. One
  that still matches by position can read the new data as other values, without an error.
- Put the codec in the companion object. Anywhere else, import it with `.given` in each file that
  derives a codec of a type with that enum in it. Where it is missing, the enum is matched by position,
  without an error. A sealed trait that extends another one needs a codec of its own. If the cases are in
  other objects, put the companion object after them in the file.
- The enum must not say `derives Encoder` or `derives Decoder` too. From Scala 3.7, those go first.
- With a reader schema, Avro matches the symbols before avro4s sees them: by name, without aliases.
- The derived schema ignores the `@AvroName` of a case in a Scala 3 enum that extends `java.lang.Enum`,
  and an `@AvroName` that is the name of the enum itself. There, the symbol of the case is its name in
  Scala (in a `java.lang.Enum`: its `toString`). To use the derived schema, give such a case an
  `@AvroAlias` with that symbol.

The next major version will match by name. `EnumMapping.LegacyPositional` keeps the old way.

#### Old enum data

Data that avro4s wrote by position can have wrong symbols in it. Neither the data nor its schema says so:
another program, or another version of the same program, can write the same bytes with the same schema
and mean something else. So convert only data that you know avro4s wrote by position, and the data of
each version of the program that wrote it on its own. A codec reads such data right if it reads each
symbol that this version wrote as the case that it meant.

1. Let that version print which symbol it writes for each case: with its version of avro4s, and without
   a codec by name. `schema` is the schema of the enum that it gives to avro4s. (For a sealed trait, list
   the cases yourself. If you cannot run that version any more, find out from data that has each case in
   it, and that you know the values of.)

   ```scala
   for (size <- Size.values) println(s"$size is written as ${Encoder[Size].encode(schema)(size)}")
   ```

2. In the program of today, write down what each printed symbol means, with one entry for each line of
   step 1. Then let the codec by name read these symbols, with the same `schema`:

   ```scala
   val meaning = Map("Large" -> Size.Small, "Small" -> Size.Large)
   val byName = EnumCodec[Size](EnumMapping.ByName).decode(schema)
   // By identity: a case object can be equal to another one.
   val misread = meaning.filterNot((symbol, size) => Try(byName(new GenericData.EnumSymbol(schema, symbol))).toOption.exists(_ eq size))
   ```

   If `misread` is empty, the codec by name reads the data right, and you are done. Do not conclude it
   from the names or the order of the cases: for example, a case can have an `@AvroName` that is the name
   of another case.

   - A case that is new since then is not in the data. Leave it out.
   - A case that is gone since then is read as the default of its field, or as an error. If you want
     another value for it, give it the case of today that it means; step 2 then asks you to convert.
   - A case that has another name today can get an `@AvroAlias` with the symbol that it was written as.
     Then avro4s reads the data right. Other programs still read the symbols as they are; convert the data
     if they matter.
   - This holds when the data is read without a reader schema, or with one that has each symbol of
     step 1. Avro ignores aliases when it reads with a reader schema. With an enum default in it, a symbol
     that it does not have is read as that default, without an error.

3. Otherwise, convert the data. In the companion object, replace the codec by a decoder that reads each
   symbol as what it means, and an encoder by name. (Before Scala 3.7, the old codec would go first.)

   ```scala
   object Size {
     // The meaning of step 2.
     private val meaning = Map("Large" -> Size.Small, "Small" -> Size.Large)

     given Decoder[Size] = schema => {
       // Only for data of the version of step 1. Another schema is surely other data.
       require(schema.getEnumSymbols == java.util.List.of("Large", "Small"), s"Not the schema of the old data: $schema")
       symbol => meaning(symbol.toString)
     }
     given Encoder[Size] = EnumCodec(EnumMapping.ByName)
   }
   ```

   Read each file with a stream of its own. Use `.build` for data files and pass the original
   writer schema to `.build(schema, schema)` for binary and JSON. Use a separate decoder for
   each historical enum layout. A shared `FromRecord` can reuse the enum mapping it prepared
   for a different schema. Write the data to new files.

4. Put the codec by name back. Let the program of today read the new files, and compare with what the
   version that wrote the old files reads in them. Replace the old files only if they are the same. Do
   not convert a file twice: that can make its values wrong again.

Two more examples of why only the codecs can say it:

- `enum Rank extends java.lang.Enum[Rank] { case Low; @AvroSortPriority(10) case High }` has the derived
  schema `Low, High`, but avro4s 5.3.0 writes `Low` as `High`, and `High` as `Low`. Versions before 5.2.1
  do not: they ignore the annotations on the cases of a Scala 3 enum.
- In nested sealed traits, the order of the cases also depends on the names of the objects and packages
  that they are in.

**Note**: Although the library is published under the group ID `com.natural-transformation`, the package imports remain the same as the original Avro4s library (`com.sksamuel.avro4s`). This ensures backward compatibility with existing codebases, requiring no changes to import statements.

## Commercial Support
If your company is considering this fork for production, we can assist with both **adoption** and **migration**. Because each use case varies, pricing is arranged on an individual basis. For inquiries, please contact [Natural Transformation](mailto:zli@natural-transformation.com).

## Reproducibility and Security
We provide a strong guarantee of reproducibility and security by utilizing Nix for both local development and GitHub Actions CI. This approach ensures that every environment, from your local machine to our CI pipelines, uses exactly the same dependencies. As a result, we achieve the highest levels of reproducibility and security, eliminating discrepancies across different environments.

## Contributing and Issue Reporting
We welcome all contributions—bug reports, feature requests, and pull requests. Before contributing, please:
- Check existing [issues](../../issues) and [pull requests](../../pulls) to avoid duplication
- Ensure any changes align with this project’s focus on Java 21+, Scala 3, and Nix support

We appreciate your feedback and help in making this fork even better!
