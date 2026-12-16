# Data-file failure recovery

Data-file streams still use Avro to parse the header, resolve schemas, validate
block sizes and sync markers, and decompress blocks. avro4s now reads datums from
each complete block itself, retaining the existing direct-reader path.

**Upgrade from 5.3.0.** Code that counts failures or stops at the first one
may see a different sequence. A failed first record could previously cause
the rest of the block to be skipped silently. If a datum cannot be read and
its boundary is unknown, the stream now reports the original error, discards
the rest of that block, then resumes at the next block.
If the declared count says additional records were skipped, the next iterator
result is a `SkippedDataFileRecordsException` whose `skippedRecords: Long` gives
their count. One notice describes the entire skipped portion. A corrupt large
count therefore cannot produce billions of failure objects.

`tryIterator` returns these errors as `Failure`s. `iterator.next()` throws them.
Callers that catch them can continue. Both iterator views share the same position
and pending result, including repeated `hasNext` calls. An avro4s decoder failure
after a complete datum (including direct-reader conversion failures) does not
skip other records. The record's original error is retained.

Detected framing errors, truncated payloads, invalid sync markers and
decompression failures end iteration after one error. Surplus bytes after
the last declared record produce an error after that record and allow
reading to continue at the next block. EOF at a complete block boundary
or immediately after the file header remains a clean end.

## Avro integration constraint

On Avro 1.12.2, `CheckedDataFileStream` inspects the buffered input and block
state to detect EOF inside a multi-byte record count. An application packaged
as a fat jar may omit Avro's manifest or replace it with its own title and
version. Only a manifest titled `Apache Avro` supplies the Avro version.
When the version is unknown, the same check runs if the three fields have the
expected names and types and are accessible, mutable instance fields.
A different reported Avro version, a layout mismatch or denied reflective
access selects Avro's public API, which can report that
incomplete count as clean EOF. Counting reads on the underlying stream cannot
resolve the ambiguity because Avro reads ahead.

Once a positive count is complete, a missing or truncated block size is
terminal in both modes. Avro can return the previous block's buffer when
two consecutive counts match. The stream rejects that same buffer object
before decoding any records again. Identical payloads in distinct blocks
are valid. This check relies on Avro creating a fresh `ByteBuffer` view for
each new block, even when it reuses the backing array. Recheck that behavior
and the reflective field layout when upgrading Avro.

Tests cover first/middle/last datum failures, resolved and direct reads, null and
deflate compression, shared iterators, skipped counts, partial counts, clean EOF,
and surplus bytes. Existing truncation, conversion and source-failure suites are
also retained.
