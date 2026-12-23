package skobkin.bankrobber.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Device-local time for display. */
fun formatTime(epochMillis: Long): String =
    // Not kept: a formatter stays with the language it was created in, and the listener keeps this
    // process alive when the user changes it.
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
        .format(Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()))
