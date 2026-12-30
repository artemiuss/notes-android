package io.github.artemiuss.notes.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import io.github.artemiuss.notes.R
import io.github.artemiuss.notes.sync.Saved
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.time.format.FormatStyle
import java.util.Locale

/** The current time. Screenshots need a fixed one. */
val LocalNow = staticCompositionLocalOf<() -> Long> { System::currentTimeMillis }

/** The time for today, "Yesterday", or a date without the year if it is this year. */
fun formatWhen(context: Context, locale: Locale, at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val moment = Instant.ofEpochMilli(at).atZone(zone)
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val day = moment.toLocalDate()
    if (day == today.minusDays(1)) return context.getString(R.string.yesterday)
    val skeleton = when {
        day == today -> if (DateFormat.is24HourFormat(context)) "Hm" else "hm"
        day.year == today.year -> "dMMM"
        else -> "dMMMy"
    }
    return format(moment, DateFormat.getBestDateTimePattern(locale, skeleton), locale)
}

@Composable
fun formatWhen(at: Long): String =
    formatWhen(LocalContext.current, LocalConfiguration.current.locales[0], at, LocalNow.current())

/** With the digits of the language, as in the texts of the app. */
fun formatNumber(number: Int, locale: Locale): String = "%d".format(locale, number)

/** Always the whole date and the time. */
fun formatDateAndTime(context: Context, locale: Locale, at: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val skeleton = if (DateFormat.is24HourFormat(context)) "dMMMyHm" else "dMMMyhm"
    // Russian and Ukrainian put a letter for "year" after it, which only costs space here.
    val pattern = DateFormat.getBestDateTimePattern(locale, skeleton).replace(YEAR, "")
    return format(Instant.ofEpochMilli(at).atZone(zone), pattern, locale)
}

/** Android has patterns for a few languages that Java cannot read. A date in another form is better than a crash. */
private fun format(moment: ZonedDateTime, pattern: String, locale: Locale): String = try {
    DateTimeFormatter.ofPattern(pattern, locale).withDecimalStyle(DecimalStyle.of(locale)).format(moment)
} catch (_: IllegalArgumentException) {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(Locale.ROOT).format(moment)
}

private val YEAR = Regex("""[\s\u00A0\u202F]*'[гр]'?\.?'?""")

private const val DAY = 24L * 60 * 60 * 1000

/** Notes.cleanUp keeps saved texts for 30 days, counted in [Saved.age]. */
val Saved.daysLeft: Int get() = ((30 * DAY - age + DAY - 1) / DAY).toInt().coerceAtLeast(0)
