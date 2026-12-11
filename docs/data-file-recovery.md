# Data-file failure recovery

Data-file streams still use Avro to parse the header, resolve schemas, validate
block sizes and sync markers, and decompress blocks. avro4s now reads datums from
each complete block itself, retaining the existing direct-reader path.

When a datum cannot be read, its byte boundary is unknown. The stream reports the
original error, discards the rest of that block, then resumes at the next block.
If the declared count says additional records were skipped, the next iterator
result is a `SkippedDataFileRecordsException` whose `skippedRecords: Long` gives
their count. One notice describes the entire skipped portion; a corrupt large
count therefore cannot produce billions of failure objects.

`tryIterator` returns these errors as `Failure`s. `iterator.next()` throws them;
callers that catch them can continue. Both iterator views share the same position
and pending result, including repeated `hasNext` calls. An avro4s decoder failure
after a complete datum (including direct-reader conversion failures) does not
skip other records. The record's original error is retained.

A malformed block header, truncated payload, invalid sync marker or decompression
failure ends iteration after one error: the next physical boundary cannot safely
be recovered with Avro's API. Surplus bytes after a block's last declared record
produce an error after that record, then permit continuing at the next block.
Clean EOF after the header or a complete block is still EOF. EOF inside the count
or size is now an error, including a partial multi-byte count.

## Avro integration constraint

`CheckedDataFileStream` is an internal reflective adapter, guarded by Avro's
implementation version (1.12.2) and the types of its decoder and block fields. The public `DataFileStream`
API swallows EOF inside the count and does not expose the buffered input position;
counting reads on the source cannot distinguish this because Avro reads ahead.
The adapter checks those fields without copying Avro's framing/decompression code
or adding classes to Avro's package. Recheck it when upgrading Avro. If the version
is different or reflection is denied (for example by module encapsulation), it
falls back to the previous public-API truncation check. Ordinary reads and datum
failure recovery still work; a count truncated before its terminating byte can
then remain indistinguishable from clean EOF. Tests exercise that fallback
explicitly as well as requiring the stronger check on the pinned classpath build.

Tests cover first/middle/last datum failures, resolved and direct reads, null and
deflate compression, shared iterators, skipped counts, partial counts, clean EOF,
and surplus bytes. Existing truncation, conversion and source-failure suites are
also retained.
