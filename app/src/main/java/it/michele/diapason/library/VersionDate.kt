package it.michele.diapason.library

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The day written in a file name, e.g. "23062026-Song-full-band" (23 June 2026) or
 * "2026-06-23 rehearsal". Day-month-year and year-month-day are both understood, with or without
 * separators; null when there is no valid date.
 */
fun dateInName(name: String): LocalDate? {
    for (match in DAY_FIRST.findAll(name)) {
        val (day, month, year) = match.destructured
        validDate(year, month, day)?.let { return it }
    }
    for (match in YEAR_FIRST.findAll(name)) {
        val (year, month, day) = match.destructured
        validDate(year, month, day)?.let { return it }
    }
    return null
}

private fun validDate(year: String, month: String, day: String): LocalDate? = try {
    LocalDate.of(year.toInt(), month.toInt(), day.toInt())
} catch (_: DateTimeException) {
    null // e.g. 31 February
}

/** 23062026, 23-06-2026, 23.06.2026, 23_06_2026 (not inside a longer number). */
private val DAY_FIRST = Regex("(?<!\\d)(\\d{2})[-_. ]?(\\d{2})[-_. ]?((?:19|20)\\d{2})(?!\\d)")

/** 20260623, 2026-06-23, 2026_06_23. */
private val YEAR_FIRST = Regex("(?<!\\d)((?:19|20)\\d{2})[-_. ]?(\\d{2})[-_. ]?(\\d{2})(?!\\d)")

/**
 * When a recording was made, from the date a recorder app writes inside the file
 * ("20261007T183937.000Z"), in milliseconds. A bare year (the release year of a song) is ignored.
 */
fun dateInTag(value: String?): Long? {
    val m = TAG_DATE.find(value ?: return null) ?: return null
    val (y, mo, d, h, mi, s) = m.destructured
    return try {
        val time = LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
        if (time.year < 1950) null else time.toInstant(ZoneOffset.UTC).toEpochMilli()
    } catch (_: DateTimeException) {
        null
    }
}

private val TAG_DATE = Regex("(\\d{4})(\\d{2})(\\d{2})T(\\d{2})(\\d{2})(\\d{2})")

/**
 * The day of a version of a song: written in one of its [names], else recorded in the file
 * ([tagDate]), else [fallback] (the day it was imported).
 */
fun versionDate(names: List<String>, tagDate: Long?, fallback: Long): Long {
    // Noon, so the day stays the same in nearby time zones.
    names.firstNotNullOfOrNull { dateInName(it) }?.let {
        return it.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
    return tagDate ?: fallback
}
