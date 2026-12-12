package com.sksamuel.avro4s

/** A data-file read failure made these subsequent records in the same block unreadable. */
final class SkippedDataFileRecordsException(val skippedRecords: Long)
  extends Avro4sException(s"Skipped $skippedRecords remaining record(s) in a damaged data-file block")
