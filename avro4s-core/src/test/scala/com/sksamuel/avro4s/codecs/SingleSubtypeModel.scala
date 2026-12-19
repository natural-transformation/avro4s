package com.sksamuel.avro4s.codecs

/**
  * Sealed traits with one record subtype. The fixture generator in
  * `src/test/resources/single-subtype` compiles this file with released versions too, so it
  * uses nothing but plain Scala.
  */
object SingleSubtypeModel {
  sealed trait Event
  final case class Created(id: String, amount: Long) extends Event

  final case class Envelope(event: Event, tail: Int)
  final case class Batch(events: List[Event], byKey: Map[String, Event], tail: Int)

  /** Its bare record has no bytes, and its one-branch union has one. */
  sealed trait Only
  final case class Empty() extends Only

  val first: Event = Created("a", 7L)
  // What a reader with just the bare schema finds in the one-branch bytes of `first`.
  val second: Event = Created("", 1L)
  val events: List[Event] = List(first, second)
  val envelopes: List[Envelope] = events.zipWithIndex.map((event, i) => Envelope(event, i + 41))
  // One entry per map, so the bytes do not depend on the order of a map.
  val batch: Batch = Batch(events, Map("k" -> first), 43)
}
