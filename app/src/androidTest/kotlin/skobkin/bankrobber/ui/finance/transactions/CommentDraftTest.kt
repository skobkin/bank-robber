package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.storage.EventLookup

/** A notification is reached again through its transaction, with its first screen still below. */
@RunWith(AndroidJUnit4::class)
class CommentDraftTest : TransactionUiTestBase() {
    private lateinit var event: String

    @Test
    fun aCommentSavedFromAboveIsWhatTheScreenBelowShows() {
        openAgainWithADraft()

        type("Comment", "Newer comment")
        tap("Save comment")
        awaitText("Saved")
        backToTheFirstScreen()

        await(field("Comment") and hasText("Newer comment"))
        awaitText("Saved")
        awaitGone(hasText("Unsaved changes"))
        node(hasText("Save comment") and hasClickAction()).assertIsNotEnabled()
        assertEquals("Newer comment", storedComment())
        tapIcon("Back")
        awaitText("Clear all")
        rule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun whatIsTypedAboveStaysUnsavedBelowAndIsAskedAboutThere() {
        openAgainWithADraft()

        type("Comment", "Newer draft")
        systemBack()
        awaitText("Paid from account")
        rule.onNode(isDialog()).assertDoesNotExist()
        systemBack()

        await(field("Comment") and hasText("Newer draft"))
        awaitText("Unsaved changes")
        assertEquals(null, storedComment())
        systemBack()
        awaitText("Discard unsaved comment?")
    }

    @Test
    fun theSharedDraftSurvivesRecreation() {
        openAgainWithADraft()

        rule.activityRule.scenario.recreate()

        await(field("Comment") and hasText("Older draft"))
        awaitText("Unsaved changes")
        tapIcon("Back")
        awaitText("Paid from account")
        rule.onNode(isDialog()).assertDoesNotExist()
        tapIcon("Back")
        await(field("Comment") and hasText("Older draft"))
        tapIcon("Back")
        awaitText("Discard unsaved comment?")
    }

    @Test
    fun anotherNotificationAboveHasADraftOfItsOwnAndAsks() {
        event = record()
        store(purchase(), events = setOf(event, record("Another payment")))
        tap("History")
        tap(hasText(TITLE) and hasClickAction())
        type("Comment", "Older draft")
        tap(hasText("Expense") and hasClickAction())
        awaitText("Paid from account")
        tap(hasText("Another payment") and hasClickAction())
        await(field("Comment"))
        awaitGone(field("Comment") and hasText("Older draft"))

        type("Comment", "Other draft")
        tapIcon("Back")
        awaitText("Discard unsaved comment?")
        tapInDialog("Discard")

        awaitText("Paid from account")
        tapIcon("Back")
        await(field("Comment") and hasText("Older draft"))
    }

    /** History, the notification with a comment typed on it, its transaction, the notification again. */
    private fun openAgainWithADraft() {
        event = record()
        store(purchase(), events = setOf(event))
        tap("History")
        tap(hasText(TITLE) and hasClickAction())
        type("Comment", "Older draft")
        tap(hasText("Expense") and hasClickAction())
        awaitText("Paid from account")
        tap(hasText(TITLE) and hasClickAction())
        await(field("Comment") and hasText("Older draft"))
        awaitText("Unsaved changes")
    }

    private fun backToTheFirstScreen() {
        tapIcon("Back")
        awaitText("Paid from account")
        tapIcon("Back")
    }

    private fun storedComment() =
        (runBlocking { container.events.find(event) } as EventLookup.Found).event.comment
}
