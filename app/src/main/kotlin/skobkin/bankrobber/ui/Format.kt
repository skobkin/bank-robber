package skobkin.bankrobber.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val dateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)

/** Device-local time for display. */
fun formatTime(epochMillis: Long): String =
    dateTime.format(Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()))
