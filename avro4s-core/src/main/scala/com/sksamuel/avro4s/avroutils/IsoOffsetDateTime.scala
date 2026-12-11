package com.sksamuel.avro4s.avroutils

import java.nio.charset.StandardCharsets
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.{LocalDate, LocalDateTime, LocalTime, Month, OffsetDateTime, ZoneOffset}

/**
  * Formats and parses [[OffsetDateTime]] values in the common shape of
  * `DateTimeFormatter.ISO_OFFSET_DATE_TIME`, for example `2026-12-08T13:45:30.123+02:00`.
  *
  * The JDK formatter is general. It allocates a builder, a print or parse context and
  * a map of parsed fields. These fast paths write and read the characters directly.
  *
  * Both directions handle only the common shape and leave the rest to the JDK formatter:
  *  - format: years 0 to 9999. Other years need a sign or more digits.
  *  - parse (`parseOrNull`): exactly `yyyy-MM-ddTHH:mm:ss`, an optional fraction of 1 to 9 digits,
  *    and `Z`, `+HH:MM` or `+HH:MM:SS`, with every field in range.
  *    The formatter accepts exactly these strings and returns the same value for them.
  *    Any other input, valid or not, returns null. The caller then uses the formatter,
  *    so its leniency and its exceptions stay the same.
  */
private[avro4s] object IsoOffsetDateTime {

  private val Formatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

  // Offsets are limited to +-18:00, like ZoneOffset.
  private val MaxOffsetSeconds = 18 * 3600

  // The offsets in whole quarter hours, from -18:00 to +18:00. ZoneOffset.ofTotalSeconds
  // returns its own shared instance for these, but it boxes the seconds to look it up.
  // This table holds those same shared instances, so parsing returns the same objects
  // as the JDK parser, without the box. Other offsets still go to ofTotalSeconds.
  private val QuarterHour = 15 * 60
  private val QuarterHourOffsets: Array[ZoneOffset] =
    Array.tabulate(2 * MaxOffsetSeconds / QuarterHour + 1)(i => ZoneOffset.ofTotalSeconds((i * QuarterHour) - MaxOffsetSeconds))

  private def zoneOffset(totalSeconds: Int): ZoneOffset =
    if (totalSeconds % QuarterHour == 0) QuarterHourOffsets((totalSeconds + MaxOffsetSeconds) / QuarterHour)
    else ZoneOffset.ofTotalSeconds(totalSeconds)

  /** The same String as `value.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)`. */
  def format(value: OffsetDateTime): String = {
    val year = value.getYear
    if (year < 0 || year > 9999) value.format(Formatter) else formatCommon(value, year)
  }

  private def formatCommon(value: OffsetDateTime, year: Int): String = {
    // The formatter drops trailing zeros of the fraction, and the dot when it is zero.
    var fraction = value.getNano
    var fractionDigits = if (fraction == 0) 0 else 9
    while (fractionDigits > 0 && fraction % 10 == 0) {
      fraction = fraction / 10
      fractionDigits -= 1
    }
    // The offset is Z for zero, else +HH:MM, with :SS only when the seconds are not zero.
    val offsetSeconds = value.getOffset.getTotalSeconds
    val absOffset = Math.abs(offsetSeconds)
    val offsetLength = if (offsetSeconds == 0) 1 else if (absOffset % 60 == 0) 6 else 9
    val fractionLength = if (fractionDigits == 0) 0 else fractionDigits + 1

    val out = new Array[Byte](19 + fractionLength + offsetLength)
    writeDigits(year, out, 0, 4)
    out(4) = '-'
    writeDigits(value.getMonthValue, out, 5, 2)
    out(7) = '-'
    writeDigits(value.getDayOfMonth, out, 8, 2)
    out(10) = 'T'
    writeDigits(value.getHour, out, 11, 2)
    out(13) = ':'
    writeDigits(value.getMinute, out, 14, 2)
    out(16) = ':'
    writeDigits(value.getSecond, out, 17, 2)
    if (fractionDigits > 0) {
      out(19) = '.'
      writeDigits(fraction, out, 20, fractionDigits)
    }
    val o = 19 + fractionLength
    if (offsetSeconds == 0) out(o) = 'Z'
    else {
      out(o) = if (offsetSeconds < 0) '-' else '+'
      writeDigits(absOffset / 3600, out, o + 1, 2)
      out(o + 3) = ':'
      writeDigits(absOffset / 60 % 60, out, o + 4, 2)
      if (offsetLength == 9) {
        out(o + 6) = ':'
        writeDigits(absOffset % 60, out, o + 7, 2)
      }
    }
    // All characters are ASCII, so ISO-8859-1 gives one char per byte.
    new String(out, StandardCharsets.ISO_8859_1)
  }

  /** Writes `value` as exactly `digits` decimal digits, zero padded. */
  private def writeDigits(value: Int, out: Array[Byte], offset: Int, digits: Int): Unit = {
    var remaining = value
    var i = offset + digits - 1
    while (i >= offset) {
      out(i) = ('0' + remaining % 10).toByte
      remaining = remaining / 10
      i -= 1
    }
  }

  /**
    * Parses `text` when it has the common shape. Returns null otherwise, and the
    * caller then uses `OffsetDateTime.parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME)`.
    */
  def parseOrNull(text: String): OffsetDateTime = parseCommon(text.length, text.charAt(_))

  /**
    * Parses the first `length` bytes of UTF-8 text, such as the bytes of a Utf8, without
    * building a String. The common shape is ASCII only, and for ASCII each byte is one char.
    * A non ASCII byte is negative here, so it never matches a digit or a separator.
    * Returns null when the text does not have the common shape.
    */
  def parseOrNull(bytes: Array[Byte], length: Int): OffsetDateTime = parseCommon(length, i => bytes(i).toChar)

  /**
    * The common shape parser. Returns null when the text is not in the common shape
    * or a field is out of range. `charAt` is inlined, so there is no function call per char.
    */
  private inline def parseCommon(length: Int, inline charAt: Int => Char): OffsetDateTime = {
    if (length < 20 || charAt(4) != '-' || charAt(7) != '-' || charAt(10) != 'T' || charAt(13) != ':' || charAt(16) != ':') null
    else {
      val year = number(charAt, 0, 4)
      val month = number(charAt, 5, 2)
      val day = number(charAt, 8, 2)
      val hour = number(charAt, 11, 2)
      val minute = number(charAt, 14, 2)
      val second = number(charAt, 17, 2)

      // An optional fraction of 1 to 9 digits. The nanos scale the digits up to 9 places.
      var pos = 19
      var nano = 0
      var fractionOk = true
      if (charAt(pos) == '.') {
        pos += 1
        val start = pos
        while (pos < length && pos - start < 9 && charAt(pos) >= '0' && charAt(pos) <= '9') {
          nano = nano * 10 + (charAt(pos) - '0')
          pos += 1
        }
        val digits = pos - start
        if (digits == 0) fractionOk = false
        var scale = digits
        while (scale < 9) {
          nano = nano * 10
          scale += 1
        }
      }

      // The offset: Z, +HH:MM or +HH:MM:SS. Its total must be within +-18:00.
      var offsetOk = false
      var offsetSeconds = 0
      if (pos < length) {
        val sign = charAt(pos)
        val rest = length - pos - 1
        if (sign == 'Z' && rest == 0) offsetOk = true
        else if ((sign == '+' || sign == '-') && (rest == 5 || rest == 8) && charAt(pos + 3) == ':') {
          val oh = number(charAt, pos + 1, 2)
          val om = number(charAt, pos + 4, 2)
          val os = if (rest == 5) 0 else if (charAt(pos + 6) == ':') number(charAt, pos + 7, 2) else -1
          val total = oh * 3600 + om * 60 + os
          if (oh >= 0 && om >= 0 && om <= 59 && os >= 0 && os <= 59 && total <= MaxOffsetSeconds) {
            offsetOk = true
            offsetSeconds = if (sign == '-') -total else total
          }
        }
      }

      if (!fractionOk || !offsetOk) null
      else if (year < 0 || month < 1 || month > 12 || day < 1 || hour < 0 || hour > 23 ||
        minute < 0 || minute > 59 || second < 0 || second > 59) null
      else if (day > Month.of(month).length(IsoChronology.INSTANCE.isLeapYear(year))) null
      else OffsetDateTime.of(
        LocalDateTime.of(LocalDate.of(year, month, day), LocalTime.of(hour, minute, second, nano)),
        zoneOffset(offsetSeconds))
    }
  }

  /** Reads `digits` decimal digits at `offset`. Returns -1 when one is not a digit. */
  private inline def number(inline charAt: Int => Char, offset: Int, digits: Int): Int = {
    var result = 0
    var i = offset
    while (i < offset + digits && result >= 0) {
      val c = charAt(i)
      result = if (c >= '0' && c <= '9') result * 10 + (c - '0') else -1
      i += 1
    }
    result
  }
}
