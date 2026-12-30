package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionQuery

/** The question of the editor when the notification got a transaction while another one was entered. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TakenEventScreenTest : TransactionUiTestBase() {
    @Test
    fun aSecondTransactionIsSavedOnlyAfterTheQuestion() {
        val event = enterBesideAnother()

        tap("Save draft")
        awaitText(TITLE_TAKEN)
        rule.activityRule.scenario.recreate()
        awaitText(TITLE_TAKEN)
        assertEquals(1, entries().size)
        tapInDialog("Cancel")
        node(hasText("Entered by hand"))

        tap("Save draft")
        awaitText(TITLE_TAKEN)
        tapInDialog("Save as another")

        awaitThat { entries().size == 2 }
        for (entry in entries()) {
            val found = runBlocking { container.transactions.find(entry.transaction.id) }
            assertEquals(setOf(event), (found as TransactionLookup.Found).events)
        }
    }

    @Test
    fun theSavedOneIsOpenedOnlyAfterTheInputIsGivenUp() {
        enterBesideAnother()
        tap("Save draft")
        awaitText(TITLE_TAKEN)

        tapInDialog("Open the saved one")
        awaitText("Discard changes?")
        tapInDialog("Cancel")
        node(hasText("Entered by hand"))

        tap("Save draft")
        awaitText(TITLE_TAKEN)
        tapInDialog("Open the saved one")
        tapInDialog("Discard")

        awaitText("Link notification")
        node(hasText(MERCHANT, substring = true))
        assertEquals(1, entries().size)
    }

    /** The editor of a new transaction of a notification that gets another one behind it. */
    private fun enterBesideAnother(): String {
        val event = record()
        tap("History")
        tap(hasText(TITLE) and hasClickAction())
        tap("Create transaction")
        tap("Card, original amount and texts")
        type("Notes", "Entered by hand")
        tap(hasText("Expense") and isSelectable())
        store(purchase(), SaveAs.DRAFT, events = setOf(event))
        return event
    }

    private fun entries() = runBlocking { container.transactions.page(TransactionQuery(), null, 10) }
        .entries.map { (it as TransactionEntry.Readable).stored }

    private companion object {
        const val TITLE_TAKEN = "This notification already has a transaction"
    }
}
