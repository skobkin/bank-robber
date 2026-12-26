package skobkin.bankrobber.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import java.time.LocalDateTime

class EventContextTest {
    private fun event(postTime: Long, capturedAt: Long = 5_000, zone: String = "Europe/Berlin", offset: Int = 100) =
        CapturedEvent(
            id = "e", type = EventType.POSTED, capturedAt = capturedAt, timezoneId = zone, utcOffsetSeconds = offset,
            packageName = "com.example.bank", appLabel = null, key = "k", notificationId = 1, tag = null,
            groupKey = null, group = null, isGroupSummary = false, channelId = null, flags = 0, category = null,
            postTime = postTime, notificationWhen = 0, removalReason = null, template = null,
            text = NotificationText(), extras = emptyList(),
        )

    private val summer = 1_782_900_000_000 // July 2026
    private val winter = 1_768_000_000_000 // January 2026

    @Test
    fun thePostTimeIsUsedWithTheOffsetOfItsMoment() {
        assertEquals(Occurrence(summer, 7_200, "Europe/Berlin"), occurrenceOf(event(summer)))
        assertEquals(Occurrence(winter, 3_600, "Europe/Berlin"), occurrenceOf(event(winter)))
    }

    @Test
    fun withoutAPostTimeTheCaptureTimeIsUsed() {
        assertEquals(winter, occurrenceOf(event(0, capturedAt = winter)).at)
        assertEquals(winter, occurrenceOf(event(-1, capturedAt = winter)).at)
    }

    @Test
    fun anUnknownZoneLeavesTheRecordedOffset() {
        assertEquals(Occurrence(summer, 100, null), occurrenceOf(event(summer, zone = "Nowhere/Else")))
        assertEquals(Occurrence(summer, 100, null), occurrenceOf(event(summer, zone = "")))
    }

    @Test
    fun noNumbersMakeItThrow() {
        for (time in listOf(Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE)) {
            for (offset in listOf(Int.MIN_VALUE, Int.MAX_VALUE)) {
                for (zone in listOf("Europe/Berlin", "?")) {
                    occurrenceOf(event(time, time, zone, offset)).localDay
                }
            }
        }
        assertEquals(0, occurrenceOf(event(summer, zone = "?", offset = Int.MAX_VALUE)).offsetSeconds)
    }

    private fun local(dateTime: String, zone: String?, offset: Int) =
        localOccurrence(LocalDateTime.parse(dateTime), zone, offset)

    @Test
    fun editingStaysInTheRecordedZone() {
        assertEquals(
            Occurrence(1_782_900_000_000, 7_200, "Europe/Berlin"),
            local("2026-07-01T12:00:00", "Europe/Berlin", 3_600),
        )
        assertEquals(Occurrence(0, 3_600, null), local("1970-01-01T01:00:00", null, 3_600))
        // A zone this device does not know keeps its name and the recorded offset.
        assertEquals(Occurrence(0, 3_600, "Nowhere/Else"), local("1970-01-01T01:00:00", "Nowhere/Else", 3_600))
    }

    @Test
    fun anOverlapKeepsAValidOffset() {
        // Clocks in Berlin go back at 3:00 on 2026-10-25.
        assertEquals(3_600, local("2026-10-25T02:30:00", "Europe/Berlin", 3_600).offsetSeconds)
        assertEquals(7_200, local("2026-10-25T02:30:00", "Europe/Berlin", 7_200).offsetSeconds)
        assertEquals(7_200, local("2026-10-25T02:30:00", "Europe/Berlin", 0).offsetSeconds)
    }

    @Test
    fun aSkippedTimeMovesForward() {
        // Clocks in Berlin jump from 2:00 to 3:00 on 2026-03-29.
        assertEquals(local("2026-03-29T03:30:00", "Europe/Berlin", 7_200), local("2026-03-29T02:30:00", "Europe/Berlin", 3_600))
    }

    @Test
    fun anInstitutionIsSuggestedOnlyWhenExactlyOneActiveOneMatches() {
        val wallet = InstitutionId.random()
        val one = catalog().linkPackage(exampleBank, "com.example.bank")
        val packages = setOf("com.example.bank")
        assertEquals(exampleBank, suggestedInstitution(packages, one))
        assertEquals(null, suggestedInstitution(setOf("com.example.other"), one))
        val two = one.addInstitution(wallet, "Example Wallet", null).linkPackage(wallet, "com.example.bank")
        assertEquals(null, suggestedInstitution(packages, two))
        assertEquals(exampleBank, suggestedInstitution(packages, two.setInstitutionArchived(wallet, true)))
        assertEquals(null, suggestedInstitution(packages, one.setInstitutionArchived(exampleBank, true)))
    }
}
