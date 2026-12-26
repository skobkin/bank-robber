package skobkin.bankrobber.finance.transactions

import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.CapturedEvent
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

private fun zoneOf(id: String): ZoneId? = try {
    ZoneId.of(id)
} catch (_: DateTimeException) {
    null
}

private fun usableOffset(seconds: Int) = if (seconds in -MAX_OFFSET..MAX_OFFSET) seconds else 0

/** When [event] happened, as far as it tells: the start value of a transaction made from it. */
fun occurrenceOf(event: CapturedEvent): Occurrence {
    val at = if (event.postTime > 0) event.postTime else event.capturedAt
    val zone = zoneOf(event.timezoneId)
        ?: return Occurrence(at, usableOffset(event.utcOffsetSeconds), null)
    return Occurrence(at, zone.rules.getOffset(Instant.ofEpochMilli(at)).totalSeconds, event.timezoneId)
}

/**
 * A local time entered in the recorded zone. When clocks went back, [offsetSeconds] is kept if it
 * is one of the two that fit; a time that clocks skipped moves forward. A zone this device does not
 * know keeps its name and the offset. Meant for the years a date picker can give: at the ends of
 * [LocalDateTime] the instant has no epoch milliseconds, and this throws.
 */
fun localOccurrence(dateTime: LocalDateTime, zone: String?, offsetSeconds: Int): Occurrence {
    val zoneId = zone?.let(::zoneOf)
    if (zoneId == null) {
        val offset = ZoneOffset.ofTotalSeconds(usableOffset(offsetSeconds))
        return Occurrence(dateTime.toInstant(offset).toEpochMilli(), offset.totalSeconds, zone)
    }
    val valid = zoneId.rules.getValidOffsets(dateTime)
    val offset = valid.find { it.totalSeconds == offsetSeconds } ?: valid.firstOrNull()
    val result = offset?.let(dateTime::atOffset) ?: ZonedDateTime.of(dateTime, zoneId).toOffsetDateTime()
    return Occurrence(result.toInstant().toEpochMilli(), result.offset.totalSeconds, zone)
}

/** The institution to list first: the only active one linked to any of [packages]. */
fun suggestedInstitution(packages: Set<String>, catalog: FinanceCatalog): InstitutionId? =
    catalog.institutions.values
        .filter { institution -> !institution.archived && institution.packages.any { it in packages } }
        .singleOrNull()
        ?.id
