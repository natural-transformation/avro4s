package com.sksamuel.avro4s.enums

import com.sksamuel.avro4s.{AvroName, AvroSortPriority}

// The classes of the files in src/test/resources/enums. Released versions of avro4s wrote some of those
// files with exactly this source, so it has to compile with them too. See the README there.

sealed trait Size
case object Small extends Size
case object Medium extends Size
case object Large extends Size

enum Colour { case Red, Green, Blue }

// The order of the symbols in the derived schema is cool, warm.
@AvroName("Temperature")
sealed trait Heat
@AvroName("warm") case object Hot extends Heat
@AvroName("cool") @AvroSortPriority(5) case object Cold extends Heat

case class Shirt(id: Int,
                 size: Size,
                 colour: Colour,
                 heat: Heat,
                 spare: Option[Size],
                 sizes: List[Size],
                 colours: Map[String, Colour]) {

  /** This shirt as a line of stored.txt and read-by-released.txt: with the symbols, and not the names in Scala. */
  def line: String = {
    val symbol: Heat => String = { case Hot => "warm"; case Cold => "cool" }
    val spares = spare.fold("none")(_.toString)
    val named = colours.toList.sortBy(_._1).map((key, colour) => s"$key=$colour")
    s"$id $size $colour ${symbol(heat)} $spares ${sizes.mkString(",")} ${named.mkString(",")}"
  }
}

object Shirt {

  /** The shirts in the files of released versions. Every case is in every field. */
  val all: List[Shirt] = {
    val sizes = List[Size](Small, Medium, Large)
    val colours = List(Colour.Red, Colour.Green, Colour.Blue)
    val heats = List[Heat](Hot, Cold)
    List.tabulate(6) { i =>
      Shirt(i, sizes(i % 3), colours(i % 3), heats(i % 2), Option.when(i % 2 == 0)(sizes((i + 1) % 3)), sizes.take(i % 4),
        Map("first" -> colours((i + 1) % 3), "second" -> colours((i + 2) % 3)))
    }
  }
}
