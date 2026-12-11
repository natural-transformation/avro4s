package com.sksamuel.avro4s.enums;

/** Like {@link Pace}, as older versions of Avro generated it: without GenericEnumSymbol. Avro still accepts it. */
public enum OldPace {
  Fast, Slow, default$;

  public static final org.apache.avro.Schema SCHEMA$ = Pace.SCHEMA$;
}
