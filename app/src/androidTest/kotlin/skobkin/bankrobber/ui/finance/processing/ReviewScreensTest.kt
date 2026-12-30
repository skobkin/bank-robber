package skobkin.bankrobber.ui.finance.processing

import androidx.activity.compose.setContent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.math.BigDecimal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.rules.SyntheticReplay
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.ui.BankRobberTheme
import skobkin.bankrobber.ui.finance.rules.ruleCheckGraph
import skobkin.bankrobber.ui.finance.transactions.ProvideLookups
import skobkin.bankrobber.ui.finance.transactions.transactionGraph

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ReviewScreensTest : ReviewUiTestBase() {
    /** A transfer that lacks its destination waits as a task. */
    private fun waiting(): String {
        processingOn(listOf(SyntheticReplay.fromSavings, SyntheticReplay.fromBlack))
        val event = capture(notification(1))
        awaitState(event, DecisionState.TASK)
        return event
    }

    /** The saved state comes back, the view models do not. */
    private fun restartScreens() = rule.activityRule.scenario.onActivity {
        it.viewModelStore.clear()
        it.recreate()
    }

    @Test
    fun anItemSurvivesTheProcessAndStillResolvesOnSave() {
        val event = waiting()
        openTransactions()
        open(MISSING)
        awaitText("With your rules now")
        restartScreens()
        awaitText("With your rules now")
        tap(CREATE)
        awaitText("Save for review")
        type("Notes", "Kept over a restart")
        restartScreens()
        node(hasText("Kept over a restart"))
        assertEquals(DecisionState.TASK, state(event))

        tap("Save for review")

        awaitText("Needs review (1)")
        awaitGone(hasText(WAITING))
        assertEquals(DecisionState.DONE, state(event))
    }

    @Test
    fun anUpdateThatArrivesWhileTheItemIsOpenIsShownBeforeAnythingIsDone() {
        processingOn()
        val first = capture(notification(22))
        awaitState(first, DecisionState.DONE)
        val second = capture(notification(22, later = 40_000, body = body("5 045,70")))
        awaitState(second, DecisionState.TASK)
        openTransactions()
        open(UPDATE)
        awaitText("Dismiss")

        val third = capture(notification(22, later = 80_000, body = body("5 050,00")))
        awaitState(third, DecisionState.TASK)
        tap("Dismiss")

        await(hasText(CHANGED))
        assertEquals(DecisionState.TASK, state(second))
        assertEquals(DecisionState.TASK, state(third))
        tap("Dismiss")
        awaitThat { state(second) == DecisionState.DONE && state(third) == DecisionState.DONE }
        assertEquals(0, links(second) + links(third))
    }

    private fun body(amount: String) =
        "\u041f\u043e\u043a\u0443\u043f\u043a\u0430: 3 800 AMD ($amount \u20b8)\nDEMO TEL\n" +
            "\u0414\u043e\u0441\u0442\u0443\u043f\u043d\u043e: 470 745,23 \u20b8"

    @Test
    fun aTargetChangedOrDeletedBeforeTheTapIsNotLinked() {
        processingOn()
        val first = capture(notification(1))
        awaitState(first, DecisionState.DONE)
        val second = capture(notification(1, later = 90_000, key = "fresh"))
        awaitState(second, DecisionState.TASK)
        openTransactions()
        open(COUNTERPART)
        awaitText("Existing transactions")

        val prepared = entries().single()
        runBlocking { container.transactions.review(prepared.transaction.id, prepared.revision, SaveAs.APPROVED) }
        tap("Link as evidence")
        await(hasText(CHANGED))
        assertEquals(0, links(second))

        val approved = entries().single()
        runBlocking { container.transactions.delete(approved.transaction.id, approved.revision) }
        tap("Link as evidence")
        awaitGone(hasText("Link as evidence"))
        assertEquals(DecisionState.TASK, state(second))
        assertEquals(0, entries().size)
    }

    @Test
    fun aPickedTransactionIsLinked() {
        val event = waiting()
        val other = store(purchase()).transaction
        openTransactions()
        open(MISSING)
        tap("Link to an existing one")
        awaitText("Choose a transaction")
        systemBack()
        awaitText("With your rules now")
        tap("Link to an existing one")
        open(MERCHANT)
        await(hasText("Existing transactions"))
        tap("Link as evidence")

        awaitThat { state(event) == DecisionState.DONE }
        assertEquals(other, stored(other))
        assertEquals(1, links(event))
    }

    @Test
    fun recordedAroundASwitchIsDecidedOrLeftForManualUse() {
        processingOn()
        val events = listOf(append(notification(14)), append(notification(22)), append(notification(27)))
        // Unreadable settings and a reset leave what was never looked at to the owner.
        changeDatabase { it.execSQL("UPDATE processing SET payload = x'0102'") }
        runBlocking {
            container.processing.resetToOff()
            container.processing.change { ProcessingSettings(default = ProcessingMode.PREPARE) }
            container.processing.processPending()
        }
        events.forEach { awaitState(it, DecisionState.UNCERTAIN) }
        assertEquals(0, entries().size)
        rule.runOnUiThread {
            rule.activity.setContent {
                BankRobberTheme {
                    ProvideLookups(container.lookups) {
                        val nav = rememberNavController()
                        NavHost(nav, startDestination = UNCERTAIN_ROUTE) {
                            ruleCheckGraph(nav, container)
                            transactionGraph(
                                nav,
                                container,
                                onEvent = {},
                                keepsDraft = { false },
                                eventPicker = { _, _, _ -> },
                            )
                        }
                    }
                }
            }
        }

        awaitText("Recorded around a switch")
        await(hasText("DEMO TEL", substring = true))
        screenshot("uncertain-list")
        open("iBank.Games")
        awaitText("It was recorded while processing was being switched, so it was not prepared by itself.")
        screenshot("uncertain-item")
        tap("Dismiss")
        awaitThat { state(events[0]) == DecisionState.DONE }
        awaitGone(hasText("iBank.Games", substring = true))

        tap("Leave all for manual use")
        await(hasText("2 notifications are taken off this list", substring = true))
        tapInDialog("Cancel")
        assertEquals(DecisionState.UNCERTAIN, state(events[1]))
        tap("Leave all for manual use")
        tapInDialog("Leave all for manual use")

        awaitText("Nothing is left here.")
        assertEquals(DecisionState.DONE, state(events[1]))
        assertEquals(DecisionState.DONE, state(events[2]))
        assertEquals(0, entries().size)
    }

    @Test
    fun theDashboardDoesNotCreateTheFinanceData() {
        runBlocking { container.finance.reset() }
        rule.activityRule.scenario.recreate()

        awaitText("Transactions")
        Thread.sleep(SETTLE)

        assertFalse(databaseExists)
    }

    @Test
    fun fromTheNotificationToAnApprovedTransaction() {
        processingOn()
        val settings = container.settings.settings.value
        val event = append(notification(22))
        runBlocking { container.events.setComment(event, "synthetic comment") }
        val recorded = runBlocking { container.events.find(event) }
        wake()
        awaitState(event, DecisionState.DONE)
        assertToReview(1)

        openTransactions()
        await(hasText(PREPARED))
        screenshot("list-prepared")
        open(PREPARED)
        tap("Edit")
        type("Amount", "5000")
        tap("Save for review")
        awaitThat { entries().single().transaction.primary.money.amount == BigDecimal("5000") }
        awaitText("Approve")
        tap("Approve")

        awaitThat { entries().single().transaction.review == Review.APPROVED }
        assertEquals(recorded, runBlocking { container.events.find(event) })
        assertEquals(settings, container.settings.settings.value)
    }

    @Test
    fun theItemAndTheListStayUsableWithLargeTextInTheDark() {
        waiting()
        useDarkTheme()
        useLargeFont()

        openTransactions()
        await(hasText("Needs review (1)") and isSelectable())
        await(hasText(WAITING))
        screenshot("list-large-dark")
        open(MISSING)
        node(hasText("Dismiss") and hasClickAction())
        screenshot("item-large-dark-actions")
        node(hasText("With your rules now"))
        screenshot("item-large-dark-report")
    }

    private companion object {
        const val SETTLE = 2_000L
        const val CHANGED = "Something changed since this was shown, so nothing was done. Look at it, then tap again."
    }
}
