package com.sksamuel.avro4s.enums;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericEnumSymbol;

/** An enum like those that Avro generates for Java. Avro puts them in the specific records that it reads. */
public enum Pace implements GenericEnumSymbol<Pace> {
  Fast, Slow;

  public static final Schema SCHEMA$ = new Schema.Parser().parse(
      "{\"type\":\"enum\",\"name\":\"Pace\",\"namespace\":\"com.sksamuel.avro4s.enums\",\"symbols\":[\"Fast\",\"Slow\"]}");

  @Override
  public Schema getSchema() {
    return SCHEMA$;
  }
}
