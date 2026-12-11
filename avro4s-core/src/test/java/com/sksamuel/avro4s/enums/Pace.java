package com.sksamuel.avro4s.enums;

import org.apache.avro.Schema;
import org.apache.avro.generic.GenericEnumSymbol;

/** An enum like those that Avro generates for Java. Avro puts them in the specific records that it reads. */
public enum Pace implements GenericEnumSymbol<Pace> {
  // The last one is the symbol "default". Java does not allow that name, so Avro adds a $ to it.
  Fast, Slow, default$;

  public static final Schema SCHEMA$ = new Schema.Parser().parse(
      "{\"type\":\"enum\",\"name\":\"Pace\",\"namespace\":\"com.sksamuel.avro4s.enums\",\"symbols\":[\"Fast\",\"Slow\",\"default\"]}");

  @Override
  public Schema getSchema() {
    return SCHEMA$;
  }
}
