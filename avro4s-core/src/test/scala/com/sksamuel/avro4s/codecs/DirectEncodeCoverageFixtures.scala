package com.sksamuel.avro4s.codecs

import com.sksamuel.avro4s.{AvroSchema, Encoder, ImmutableRecord, SchemaFor}
import org.apache.avro.Schema
import org.apache.avro.util.Utf8

import java.util.concurrent.atomic.AtomicInteger

/**
  * More types for the direct-encoding tests: wide records, nested options and enums, and
  * custom encoders nested at every kind of position. Each derived summon lives in its
  * own val, because every summon expands the whole derivation inline.
  */
object DirectEncodeCoverageFixtures {

  import DirectEncodeFixtures.{Circle, Inner, Planet, Shape, Square}

  /** More than 22 fields. */
  final case class Wide25(f01: Int, f02: Long, f03: String, f04: Double, f05: Boolean,
                          f06: Int, f07: Long, f08: String, f09: Double, f10: Boolean,
                          f11: Int, f12: Long, f13: String, f14: Double, f15: Boolean,
                          f16: Int, f17: Long, f18: String, f19: Double, f20: Boolean,
                          f21: Option[Int], f22: Option[String], f23: List[Int], f24: Map[String, Long], f25: Planet)

  final case class NestedOptions(listOfOptions: List[Option[Inner]],
                                 optionOfList: Option[List[Option[String]]],
                                 optionOfMap: Option[Map[String, Option[Int]]],
                                 optionOfEither: Option[Either[Inner, Long]],
                                 optionOfEnum: Option[Planet],
                                 enums: List[Planet],
                                 enumMap: Map[String, Planet],
                                 sets: Set[Planet],
                                 nestedMaps: Map[String, Map[String, Int]])

  val wide25Schema: Schema = AvroSchema[Wide25]
  val wide25Encoder: Encoder[Wide25] = Encoder[Wide25]
  val nestedOptionsSchema: Schema = AvroSchema[NestedOptions]
  val nestedOptionsEncoder: Encoder[NestedOptions] = Encoder[NestedOptions]

  def wide25(i: Int): Wide25 = Wide25(
    i, i * 3L, s"s$i", i / 3.0, i % 2 == 0, -i, Long.MinValue + i, "", Double.NaN, true,
    Int.MaxValue - i, 1L << (i % 60), "é" * (i % 4), -0.0, false, 1001 + i, 99L, "x" * 70, 1e300, true,
    Option.when(i % 2 == 0)(i), Option.when(i % 3 == 0)(s"o$i"), List.tabulate(i % 5)(identity),
    (0 until i % 10).map(k => s"k$k" -> k.toLong).toMap, Planet.fromOrdinal(i % 3))

  // ---- custom encoders, counted ----

  /** Counts every `encode(schema)` call of the custom encoders below. */
  val customPreparations = new AtomicInteger()

  /**
    * A custom Inner encoder: a user's own encoder without a direct writer. It writes x
    * doubled, so its output differs from the derived encoder's.
    */
  val customInner: Encoder[Inner] = new Encoder[Inner] {
    def encode(schema: Schema): Inner => AnyRef = {
      customPreparations.incrementAndGet()
      value => ImmutableRecord(schema, Vector(Integer.valueOf(value.x * 2), new Utf8(value.name)))
    }
  }

  /** A custom Circle encoder, used as one subtype of the Shape union. */
  val customCircle: Encoder[Circle] = new Encoder[Circle] {
    def encode(schema: Schema): Circle => AnyRef = {
      customPreparations.incrementAndGet()
      value => ImmutableRecord(schema, Vector(java.lang.Double.valueOf(value.radius + 1)))
    }
  }

  /** A function encoder (`Encoder.apply`), as users write them. */
  final case class Money(cents: Long)
  val moneyEncoder: Encoder[Money] = Encoder(m => java.lang.Long.valueOf(m.cents))
  given SchemaFor[Money] = SchemaFor[Long].forType[Money]

  /** A contramap chain over a built-in encoder. */
  final case class Wallet(money: Money)
  val walletEncoder: Encoder[Wallet] = Encoder[Long].contramap[Money](_.cents).contramap[Wallet](_.money)
  given SchemaFor[Wallet] = SchemaFor[Long].forType[Wallet]

  final case class WithCustom(id: Int, inner: Inner, maybe: Option[Inner], list: List[Inner], map: Map[String, Inner],
                              shape: Shape, shapes: List[Shape], money: Money, maybeMoney: Option[Money],
                              wallet: Wallet, wallets: List[Wallet])

  val withCustomSchema: Schema = AvroSchema[WithCustom]

  // The custom givens are only in scope for this one derivation.
  val withCustomEncoder: Encoder[WithCustom] = {
    given Encoder[Inner] = customInner
    given Encoder[Circle] = customCircle
    given Encoder[Money] = moneyEncoder
    given Encoder[Wallet] = walletEncoder
    Encoder[WithCustom]
  }

  def withCustom(i: Int): WithCustom = WithCustom(
    i, Inner(i, s"in$i"), Option.when(i % 2 == 0)(Inner(-i, "")), List.fill(i % 3)(Inner(7, "l")),
    (0 until i % 4).map(k => s"m$k" -> Inner(k, "v")).toMap,
    if (i % 2 == 0) Circle(i.toDouble) else Square(i, "sq"), List(Circle(1), Square(2, "s")),
    Money(i * 100L), Option.when(i % 2 == 1)(Money(-1)), Wallet(Money(i)), List.fill(i % 3)(Wallet(Money(5))))

  /** Counts preparations of the custom encoder that fails on the first one. */
  val failingAttempts = new AtomicInteger()

  /** A custom Inner encoder whose first preparation fails. */
  val failingOnceInner: Encoder[Inner] = new Encoder[Inner] {
    def encode(schema: Schema): Inner => AnyRef = {
      if (failingAttempts.incrementAndGet() == 1) throw new IllegalStateException("custom preparation failed")
      value => ImmutableRecord(schema, Vector(Integer.valueOf(value.x), new Utf8(value.name)))
    }
  }

  final case class FailingNested(id: Int, list: List[Inner])
  val failingNestedSchema: Schema = AvroSchema[FailingNested]
  val failingNestedEncoder: Encoder[FailingNested] = {
    given Encoder[Inner] = failingOnceInner
    Encoder[FailingNested]
  }
}
