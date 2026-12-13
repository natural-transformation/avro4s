# Stream codec compatibility

## JSON reader schemas

`AvroJsonInputStream(in, writer)` reads with the writer schema. Copying that
stream with a replacement writer also changes the reader. With
`AvroJsonInputStream(in, writer, reader)`, copies keep the explicit reader
unless you supply a new one. The 5.3.0 two-field pattern
`case AvroJsonInputStream(in, writer)` works for both forms. Inspect
`stream.readerSchema` for the effective reader.

## ByteBuffer ranges and ownership

**Upgrade warning.** Call `flip()` after filling a buffer with `put`, before
passing it to `.from(buffer)`. A full, unflipped heap buffer has no
remaining bytes, so binary iteration returns no records. With spare capacity,
the unwritten tail would be read instead. A buffer created with
`ByteBuffer.wrap(bytes, offset, length)` already selects the desired range.
Do not flip it before reading.

ByteBuffer inputs and conversions now use only the bytes between `position` and
`limit`, including the backing-array offset of a slice. Reading or encoding a
buffer does not change its position, limit or mark. This corrects the former heap
buffer behavior, which exposed the entire backing array, and the former direct
and read-only buffer behavior, which consumed the buffer.

The full writable heap-buffer case still returns its backing array when an array
is requested. Partial views, direct buffers and read-only buffers return a copy.
Fixed encoders retain their own padded output array. ByteBuffer identity codecs
still return the original buffer; callers retain responsibility for its lifetime.
These rules apply to stream sources, byte/string decoders, fixed encoders and
schema-default conversion through `ByteBufferHelper`.

## Cats non-empty collections

`NonEmptyList`, `NonEmptyVector` and `NonEmptyChain` prepare their element
codecs once with the supplied array's `items` schema. This lets decoders
read record and enum elements. It also lets encoders honor an overridden
namespace for records in a union, or a supplied bytes schema for strings.
The usual derived schemas and their bytes are unchanged. Empty collections
remain invalid.

## Scalar container-file encoders

Data-file output now uses the supplied `Encoder[T]` for scalar schemas as well as
records and collections. This enables root UUID, date and temporal values, and
honors custom scalar encoders. Ordinary primitive encoders keep their Avro datum
values and wire representation. Container files still include a random sync
marker, so whole files are not byte-identical across writes.

This intentionally changes the old behavior that silently ignored a scalar
encoder. Encoder preparation and value-validation errors now surface as they do
for records. Encoding failures occur before append and are unwrapped; invalid
generic data is still reported as `DataFileWriter.AppendWriteException`. A failed
value does not prevent subsequent valid values from being written. The public
container writer continues to accept generic Avro data directly.

## Kafka serde resource cleanup

`GenericSerde` closes each successfully built input/output stream even when the
codec or iterator fails. Cleanup uses Scala `Using.resource`: an ordinary close
failure is suppressed behind an ordinary read/write failure; a close failure
following successful work is reported. Scala's standard exception-severity rules
apply when fatal errors are involved.

Binary serialization still uses its direct, in-memory writer and needs no stream
to close. Serialized bytes, tombstones, lazy codec preparation and per-call
concurrency isolation are unchanged. Closing the serde itself remains a no-op:
there is no persistent input or output stream owned by the serde.
