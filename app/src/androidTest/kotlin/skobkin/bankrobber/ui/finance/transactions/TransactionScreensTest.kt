package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.transactions.Occurrence
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.SqliteEventRepository
import skobkin.bankrobber.storage.SqliteFinanceRepository
import skobkin.bankrobber.storage.TransactionLookup

@RunWith(AndroidJUnit4::class)
class TransactionScreensTest : TransactionUiTestBase() {
    @Test
    fun aForeignDebitShowsBothAmountsInListAndDetail() {
        val purchase = purchase()
        store(purchase)

        openTransactions()
        awaitText("Needs review (1)")
        await(row() and hasText(shown("10072.38", "KZT")))
        await(row() and hasText("Original amount: ${shown("7620", "AMD")}"))
        await(row() and hasText("Example Bank \u00b7 Everyday \u00b7 KZT"))

        tap(row())
        awaitText("Paid from account")
        awaitText("Example Bank \u00b7 Everyday \u00b7 KZT")
        awaitText(shown("7620", "AMD"))
        awaitPart("Asia/Yerevan (UTC+04:00)")
        awaitText("Merchant text")
        awaitText("No notification is linked.")
    }

    @Test
    fun approvalIsBlockedByGapsUntilTheyAreFilled() {
        val purchase = purchase(account = null)
        val stored = store(purchase)

        openTransactions()
        await(row() and hasText("Missing: account"))
        tap(row())
        awaitText("Needed for approval")
        awaitText("\u2022 account")
        node(hasText("Approve") and hasClickAction()).assertIsNotEnabled()

        store(purchase().copy(id = purchase.id), SaveAs.KEEP, base = stored.revision)

        awaitGone(hasText("Needed for approval"))
        node(hasText("Approve") and hasClickAction()).assertIsEnabled()
        tap("Approve")
        awaitText("Return to review")
        assertEquals(Review.APPROVED, stored(purchase).review)
    }

    @Test
    fun anEntryIsIgnoredAndRestoredToReview() {
        val purchase = purchase()
        store(purchase)
        openTransactions()
        tap(row())

        tap("Ignore")
        awaitText("Restore")
        assertEquals(Review.IGNORED, stored(purchase).review)
        tapIcon("Back")
        awaitText("Nothing is waiting for review.")
        tap(hasText("Ignored") and isSelectable())
        await(row() and hasText("Ignored"))

        tap(row())
        tap("Restore")
        awaitText("Approve")
        assertEquals(Review.NEEDS_REVIEW, stored(purchase).review)
    }

    @Test
    fun settlementIsChangedAndShownAsText() {
        val purchase = purchase()
        store(purchase)
        openTransactions()
        tap(row())

        tap(hasText("Pending") and isSelectable())

        await(hasText("Pending") and isSelectable() and isSelected())
        assertEquals(Settlement.PENDING, stored(purchase).settlement)
        tapIcon("Back")
        await(row() and hasText("Settlement: Pending"))
    }

    @Test
    fun evidenceSaysWhatBecameOfTheNotification() {
        val event = record()
        store(purchase(), events = setOf(event))
        openTransactions()
        tap(row())
        await(hasText(TITLE) and hasClickAction())
        await(hasText(TEXT) and hasClickAction())

        tap(hasText(TITLE) and hasClickAction())
        awaitText("Save comment")
        tapIcon("Delete notification")
        awaitPart("1 transaction is linked to this notification.")
        tapInDialog("Delete")

        awaitText("The notification was deleted. The link stays, but its text is gone.")
        assertEquals(EventLookup.Missing, runBlocking { container.events.find(event) })
    }

    @Test
    fun aDeletedNotificationIsUnlinkedAndTheRestStays() {
        val kept = record()
        val gone = record()
        val purchase = purchase()
        store(purchase, events = setOf(kept, gone))
        val before = stored(purchase)
        runBlocking { container.events.delete(gone) }
        openTransactions()
        tap(row())
        awaitText("The notification was deleted. The link stays, but its text is gone.")

        // Those that cannot be shown come last.
        val unlink = hasText("Unlink") and hasClickAction()
        rule.onAllNodes(unlink).onLast().performScrollTo().performClick()
        awaitText("Only the link is removed. The transaction stays. The notification was deleted before.")
        tapInDialog("Unlink")

        awaitGone(hasText("The notification was deleted. The link stays, but its text is gone."))
        await(hasText(TITLE) and hasClickAction())
        assertEquals(setOf(kept), (find(purchase) as TransactionLookup.Found).events)
        assertEquals(before, stored(purchase))
    }

    @Test
    fun evidenceOfABrokenNotificationStorageIsCalledUnavailable() {
        val event = record()
        store(purchase(), events = setOf(event))
        runBlocking { (container.events as SqliteEventRepository).close() }
        File(app.noBackupFilesDir, "events.db-journal").delete()
        File(app.noBackupFilesDir, "events.db").writeText("This is not a database. ".repeat(100))

        openTransactions()
        tap(row())

        awaitText(
            "Notification storage is unavailable, so the notification cannot be shown right now.",
        )
    }

    @Test
    fun deletingATransactionLeavesItsNotification() {
        val event = record()
        val purchase = purchase()
        store(purchase, events = setOf(event))
        openTransactions()
        tap(row())

        tap("Delete")
        awaitText("Delete this transaction?")
        tapInDialog("Delete")

        awaitText("Nothing is waiting for review.")
        assertEquals(TransactionLookup.Missing, find(purchase))
        assertEquals(event, (runBlocking { container.events.find(event) } as EventLookup.Found).event.event.id)
    }

    @Test
    fun deletingAllRecordsSaysHowManyAreLinked() {
        val event = record()
        record()
        store(purchase(), events = setOf(event))

        tap("History")
        tap("Clear all")
        awaitPart("Up to 1 of these notifications has linked transactions.")
        tapInDialog("Delete all")

        awaitText("Nothing recorded yet.")
        tapIcon("Back")
        openTransactions()
        tap(row())
        awaitText("The notification was deleted. The link stays, but its text is gone.")
    }

    @Test
    fun deletingAllRecordsWarnsGenerallyWhenTheLinksAreNotKnown() {
        record()
        breakFinance()

        tap("History")
        tap("Clear all")

        awaitPart("Transactions linked to notifications stay, but lose their source text.")
        tapInDialog("Delete all")
        awaitText("Nothing recorded yet.")
    }

    @Test
    fun recreationKeepsTheChipAndTheOpenDialog() {
        val purchase = purchase()
        store(purchase)
        openTransactions()
        tap(hasText("All") and isSelectable())
        tap(row())
        tap("Delete")
        awaitText("Delete this transaction?")

        rule.activityRule.scenario.recreate()

        awaitText("Delete this transaction?")
        tapInDialog("Cancel")
        tapIcon("Back")
        await(hasText("All") and isSelectable() and isSelected())
        rule.onNode(row()).assertIsDisplayed()
    }

    @Test
    fun anUnreadableEntryIsListedExplainedAndOffersNothing() {
        val purchase = purchase()
        store(purchase)
        damage("transactions", purchase.id.value)

        openTransactions()
        await(row("This transaction cannot be read"))
        tap(row("This transaction cannot be read"))

        awaitPart("This transaction is stored but cannot be read.")
        for (action in listOf("Approve", "Ignore", "Delete")) rule.onNode(hasText(action)).assertDoesNotExist()
    }

    @Test
    fun aReadOnlyCatalogLeavesEntriesReadableAndDisablesTheActions() {
        store(purchase())
        damage("accounts", tenge.value)

        openTransactions()
        awaitText("Financial data is read-only")
        tap(row())

        awaitText("Cannot be read")
        for (action in listOf("Approve", "Ignore", "Delete")) {
            node(hasText(action) and hasClickAction()).assertIsNotEnabled()
        }
        node(hasText("Pending") and isSelectable()).assertIsNotEnabled()
    }

    @Test
    fun deletingANotificationWarnsGenerallyWhenTheLinksAreNotKnown() {
        record()
        breakFinance()

        tap("History")
        tap(hasText(TITLE) and hasClickAction())
        tapIcon("Delete notification")

        awaitPart("Transactions linked to notifications stay, but lose their source text.")
        tapInDialog("Delete")
        awaitText("Nothing recorded yet.")
    }

    private fun breakFinance() = runBlocking {
        (container.finance as SqliteFinanceRepository).close()
        File(app.noBackupFilesDir, "finance.db-journal").delete()
        File(app.noBackupFilesDir, "finance.db").writeText("This is not a database. ".repeat(100))
        container.finance.retry()
    }

    @Test
    fun anUnreadableEntryWithAnImpossibleDayHasAHeaderOfItsOwn() {
        val purchase = purchase()
        store(purchase)
        changeDatabase { it.execSQL("UPDATE transactions SET day = 1000000000000000") }

        openTransactions()

        awaitText("Unknown date")
        await(row("This transaction cannot be read"))
    }

    @Test
    fun anEntryWithADamagedDayIsListedUnderAnUnknownDateBesideTheOthers() {
        val damaged = purchase()
        store(damaged)
        store(purchase().copy(id = TransactionId.random()))
        changeDatabase { it.execSQL("UPDATE transactions SET day = day + 0.5 WHERE id = ?", arrayOf(damaged.id.value)) }

        openTransactions()

        awaitText("Unknown date")
        await(row())
        await(row("This transaction cannot be read"))
    }

    @Test
    fun scrollingLoadsOlderEntriesAndAnActionKeepsThePlace() {
        val entries = (1..130).map { number ->
            purchase().copy(
                id = TransactionId.random(),
                occurrence = Occurrence(1_780_000_000_000 + number * 1_000L, 14_400, "Asia/Yerevan"),
                merchant = "Entry $number.",
            ).also { store(it, SaveAs.DRAFT) }
        }
        openTransactions()
        await(row("Entry 130."))

        val oldest = row("Entry 1.")
        // Each step goes to the end of what is loaded, which loads more.
        rule.waitUntil(TIMEOUT) {
            rule.onNode(hasScrollToNodeAction()).performTouchInput { swipeUp(durationMillis = 100) }
            rule.onAllNodes(oldest).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(oldest)
        tap(oldest)
        tap("Ignore")
        awaitText("Restore")
        tapIcon("Back")

        await(oldest and hasText("Ignored"))
        rule.onNode(oldest).assertIsDisplayed()
        rule.onNode(row("Entry 130.")).assertDoesNotExist()
        assertEquals(Review.IGNORED, stored(entries.first()).review)
    }
}
