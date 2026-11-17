package co.godecaf.light.ui

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Times in the device's own locale. `best` turns a skeleton ("MMMd") into the locale's pattern;
 * on the phone it is Android's `DateFormat.getBestDateTimePattern`.
 */
class When(
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val locale: Locale = Locale.getDefault(),
    private val best: (Locale, String) -> String = { _, skeleton -> FALLBACK[skeleton] ?: skeleton },
) {
    private val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)

    /** A list row: today the clock time, this week the weekday, older a short date. */
    fun row(at: Long, now: Long): String {
        val t = zoned(at)
        val days = daysBetween(t, zoned(now))
        return when {
            days <= 0 -> t.format(clock)
            days < 7 -> t.format(pattern("EEE"))
            t.year == zoned(now).year -> t.format(pattern("MMMd"))
            else -> t.format(pattern("yMMMd"))
        }
    }

    /** Between messages more than an hour apart: the same, with the clock time after the day. */
    fun separator(at: Long, now: Long): String {
        val t = zoned(at)
        val days = daysBetween(t, zoned(now))
        val time = t.format(clock)
        val day = when {
            days <= 0 -> return time
            days < 7 -> t.format(pattern("EEEE"))
            t.year == zoned(now).year -> t.format(pattern("MMMd"))
            else -> t.format(pattern("yMMMd"))
        }
        return "$day $time"
    }

    private fun pattern(skeleton: String) = DateTimeFormatter.ofPattern(best(locale, skeleton), locale)

    private fun zoned(seconds: Long): ZonedDateTime = Instant.ofEpochSecond(seconds).atZone(zone)

    private fun daysBetween(a: ZonedDateTime, b: ZonedDateTime): Long =
        ChronoUnit.DAYS.between(a.toLocalDate(), b.toLocalDate())

    private companion object {
        val FALLBACK = mapOf("MMMd" to "d MMM", "yMMMd" to "d MMM y")
    }
}
