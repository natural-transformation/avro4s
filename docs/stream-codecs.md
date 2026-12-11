# Stream codec compatibility

## ByteBuffer ranges and ownership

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

`NonEmptyList`, `NonEmptyVector` and `NonEmptyChain` decoders prepare their element
decoder with the array's `items` schema. The old array-schema argument prevented
schema-sensitive element decoders, including record and enum decoders, from
reading otherwise valid data. Encoded schemas and bytes are unchanged. Empty
collections remain invalid, and each element decoder is still prepared once.
