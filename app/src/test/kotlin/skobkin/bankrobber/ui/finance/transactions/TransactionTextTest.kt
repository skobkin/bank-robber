package skobkin.bankrobber.ui.finance.transactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.AmountSlot
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.finance.transactions.SortKey
import skobkin.bankrobber.finance.transactions.amd
import skobkin.bankrobber.finance.transactions.catalog
import skobkin.bankrobber.finance.transactions.drams
import skobkin.bankrobber.finance.transactions.kzt
import skobkin.bankrobber.finance.transactions.side
import skobkin.bankrobber.finance.transactions.transaction
import skobkin.bankrobber.model.NotificationText
import java.time.Instant
import java.util.Locale
import java.util.TimeZone

class TransactionTextTest {
    /** 2026-12-31 23:30 UTC. */
    private val lastEvening = Instant.parse("2026-12-31T23:30:00Z").toEpochMilli()

    private fun <T> inZone(zone: String, block: () -> T): T {
        val before = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        return try {
            block()
        } finally {
            TimeZone.setDefault(before)
        }
    }

    @Test
    fun twoTimesWithinASecondAreToldApartByMilliseconds() = inZone("UTC") {
        val first = Occurrence(lastEvening + 40, 0, null)
        val second = Occurrence(lastEvening + 900, 0, null)

        assertEquals(
            "31.12.2026, 23:30:00.040\nUTC" to "31.12.2026, 23:30:00.900\nUTC",
            occurrenceChoices(first, second, Locale.GERMANY),
        )
        val later = Occurrence(lastEvening + 1_000, 0, null)
        assertEquals(
            occurrenceText(first, Locale.GERMANY) to occurrenceText(later, Locale.GERMANY),
            occurrenceChoices(first, later, Locale.GERMANY),
        )
    }

    @Test
    fun dayAndTimeAreThoseOfTheRecordedOffsetNotOfThePhone() = inZone("Etc/GMT+12") {
        val occurrence = Occurrence(lastEvening, 14 * 3600, "Pacific/Kiritimati")

        assertEquals("1. Januar 2027", dayText(occurrence.localDay, Locale.GERMANY, "?"))
        assertEquals(
            "01.01.2027, 13:30:00\nPacific/Kiritimati (UTC+14:00)",
            occurrenceText(occurrence, Locale.GERMANY),
        )
    }

    @Test
    fun aTimeWithoutAZoneNamesItsOffset() = inZone("Pacific/Kiritimati") {
        val occurrence = Occurrence(lastEvening, -12 * 3600, null)

        assertEquals("31. Dezember 2026", dayText(occurrence.localDay, Locale.GERMANY, "?"))
        assertEquals("31.12.2026, 11:30:00\nUTC-12:00", occurrenceText(occurrence, Locale.GERMANY))
    }

    @Test
    fun aDayThatNoCalendarHasIsCalledUnknown() {
        assertNull(dayText(SortKey.UNDATED_DAY, Locale.US, "Unknown date"))
        for (day in listOf(Long.MIN_VALUE, Long.MAX_VALUE - 1, 1_000_000_000_000_000)) {
            assertEquals("Unknown date", dayText(day, Locale.US, "Unknown date"))
        }
    }

    @Test
    fun whatIsMissingIsToldApartFromWhatDoesNotFit() {
        val entry = transaction(type = null, primary = side(drams, "1", kzt))

        val gaps = gaps(entry, catalog(), readOnly = false)

        assertEquals(listOf(Issue.MissingType), gaps.missing)
        assertEquals(listOf(Issue.CurrencyMismatch(SideRole.PRIMARY)), gaps.other)
    }

    @Test
    fun aReadOnlyCatalogDoesNotCallWhatItCannotReadGone() {
        val entry = transaction(primary = side(drams, "1", amd))

        val gone = gaps(entry, FinanceCatalog(), readOnly = false)
        val unread = gaps(entry, FinanceCatalog(), readOnly = true)

        assertEquals(2, gone.other.size)
        assertEquals(false, gone.unchecked)
        assertEquals(emptyList<Issue>(), unread.other)
        assertEquals(true, unread.unchecked)
    }

    @Test
    fun issuesFoundElsewhereAreSetApartInTheSameWay() {
        val unknown = listOf(
            Issue.UnknownAccount(SideRole.PRIMARY),
            Issue.UnknownCard(SideRole.PRIMARY),
            Issue.UnknownCurrency(AmountSlot.DESTINATION),
        )
        val found = listOf(Issue.MissingType) + unknown + Issue.UnequalAmounts

        assertEquals(
            Gaps(listOf(Issue.MissingType), unknown + Issue.UnequalAmounts, unchecked = false),
            gaps(found, readOnly = false),
        )
        assertEquals(
            Gaps(listOf(Issue.MissingType), listOf(Issue.UnequalAmounts), unchecked = true),
            gaps(found, readOnly = true),
        )
    }

    @Test
    fun theSourceTextHasEveryTitleAndTheTickerEachOnce() {
        assertEquals("Ticker only", sourceText(NotificationText(tickerText = "Ticker only")))
        assertEquals("Title\nTicker", sourceText(NotificationText(title = "Title", tickerText = "Ticker")))
        assertEquals(
            "Title\nBig title\nChat\nText",
            sourceText(
                NotificationText(title = "Title", titleBig = "Big title", conversationTitle = "Chat", text = "Text"),
            ),
        )
        assertEquals("Title\nText", sourceText(NotificationText(title = "Title", text = "Text", tickerText = "Text")))
    }
}
