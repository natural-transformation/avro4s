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

To integrate Avro4s Fork into your Scala project, add the following dependency to your build.sbt:

```scala
libraryDependencies += "com.natural-transformation" %% "avro4s-core" % "5.3.0"
```

If you need to work with [cats](https://github.com/typelevel/cats), you also need to add `avro4s-cats` to your dependencies:

```scala
libraryDependencies += "com.natural-transformation" %% "avro4s-cats" % "5.3.0"
```

For a Kafka `Serde` built on avro4s (`GenericSerde`, without Confluent schema registry integration), add `avro4s-kafka`:

```scala
libraryDependencies += "com.natural-transformation" %% "avro4s-kafka" % "5.3.0"
```

### Example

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

If a class was renamed or moved to another namespace, annotate it with
`@AvroAlias("old.namespace.OldName")`. Without that, Avro ignores the aliases of its fields, and they
take their defaults.

With a reader schema, an added `Option` field needs `= None`, because Avro knows only the defaults in
the schema. Avro's resolver also ignores logical types. So both schemas must have the same unit for a
timestamp or a time, and the same scale for a decimal. JSON streams fail if they do not.

`AvroInputStream.data[T].from(bytes).build` without a schema, and decoding a `GenericRecord`
directly, match fields by name and then by `@AvroAlias`. A field missing from the data takes its
Scala default, or `None` for an `Option`; otherwise decoding fails with an error naming the field.
Timestamps and decimals are read in the unit and type they were written in. But a `LocalDateTime` or
`LocalTime` in a data file needs a reader schema. So does an enum whose symbols have changed, unless
it is [matched by name](#enums). These paths do not apply the other Avro resolution rules, such as
enum defaults.

### Enums

A sealed trait of case objects, or a Scala 3 enum whose cases have no parameters, is an Avro enum.
The codecs that avro4s 5.x derives match its symbols **by position**: the first symbol of the schema
stands for the first case, whatever its name. With a schema that has the symbols in another order, or
new symbols among them, values are read and written as other values, without an error.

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

- If avro4s has already written data with such a schema, [convert it](#old-enum-data) first. By name,
  it is read as other values, without an error.
- If other programs with avro4s read or write data with such a schema, change all of them at the same
  time. One that still matches by position reads the new data as other values, without an error.
- Put the codec in the companion object. Anywhere else, import it with `.given` in each file that
  derives a codec of a type with that enum in it. Where it is missing, the enum is matched by position,
  without an error.
- The enum must not say `derives Encoder` or `derives Decoder` too. From Scala 3.7, those go first.
- With a reader schema, Avro matches the symbols before avro4s sees them: by name, without aliases.
- For a Scala 3 enum that extends `java.lang.Enum`, the derived schema ignores `@AvroName` and
  `@AvroSortPriority`. Give it a schema with the names of the cases. With `@AvroSortPriority`, data in
  the derived schema has to be converted too.

The next major version will match by name. `EnumMapping.LegacyPositional` keeps the old way.

#### Old enum data

Data that avro4s wrote by position, with a schema in another order or with new symbols, has the wrong
symbols in it. What they mean depends on the cases of the enum, and their order, **in the program that
wrote them**. The data does not say that. Another program can write the same bytes and mean what they
say. So convert only data that you know avro4s wrote by position, and only with the cases it had then:

1. Make a copy of the enum as it was in that program: the same cases, in the same order, with the same
   `@AvroSortPriority`. `AvroSchema[OldSize].getEnumSymbols` must be the list that
   `AvroSchema[Size].getEnumSymbols` is in that program. (For nested sealed traits, that can take other
   priorities.) In the companion object of the enum, replace the codec by one that reads with the copy,
   and one that writes by name. Do not keep the old codec: before Scala 3.7, it goes first.

   ```scala
   enum OldSize { case Small, Large }

   object Size {
     given Decoder[Size] = EnumCodec[OldSize](EnumMapping.LegacyPositional).map {
       case OldSize.Small => Size.Small
       case OldSize.Large => Size.Large
     }
     given Encoder[Size] = EnumCodec(EnumMapping.ByName)
   }
   ```

2. Read the data without a reader schema, or with the schema that it was written with as the reader
   schema: `.build` for data files, and `.build(schema, schema)` for binary and JSON. Write it to a new
   file.
3. Put the codec by name back. Convert each file only once: a second time makes the values wrong again.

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
