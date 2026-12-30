package skobkin.bankrobber.ui.finance.processing

import androidx.activity.compose.setContent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.ui.BankRobberTheme

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class NotificationListTest : ProcessingUiTestBase() {
    @Test
    fun aNotificationThatIsNotRecognizedOpensItsCheck() {
        seedBank()
        turnOn()
        arrive("Something else")
        awaitCount(DecisionState.UNMATCHED, 1)
        openList("Not recognized", 1)
        await(hasText("nothing is applied to them by itself", substring = true))

        tap(hasText("Something else"))

        await(hasText("New rule for this app"))
    }

    @Test
    fun aRuleThatCannotBeReadIsAProblemThatLeadsToTheRulesAndCanBeTriedAgain() {
        seedBank()
        val broken = save(cardPurchase())
        damage(FinanceStore.databaseFile(app), "rules", broken.value)
        turnOn()
        val event = arrive(PURCHASE)
        awaitCount(DecisionState.PROBLEM, 1)
        await(hasText(TITLE) and hasText("Problems: 1"))
        openList("Problems", 1)
        await(hasText("A rule that may be for this app cannot be read.", substring = true))
        tap("Open the rules")
        await(hasText("Delete it", substring = true) or hasText("Rules"))
        systemBack()
        val row = (container.rules.state.value as RulesState.Ready).unreadable.single().row
        runBlocking { container.rules.deleteUnreadable(row) }

        tap("Try again")

        await(hasText("There are no problems."))
        assertEquals(DecisionState.UNMATCHED, state(event))
    }

    @Test
    fun aProblemIsMarkedAsHandledOnlyAfterAConfirmation() {
        seedBank()
        val broken = save(cardPurchase())
        damage(FinanceStore.databaseFile(app), "rules", broken.value)
        turnOn()
        val event = arrive(PURCHASE)
        awaitCount(DecisionState.PROBLEM, 1)
        openList("Problems", 1)

        tap("Mark as handled")
        await(hasText("Mark as handled?") and !isDialog())
        // The question stays over a rotation.
        rule.activityRule.scenario.recreate()
        await(hasText("Mark as handled?"))
        tapInDialog("Mark as handled")

        await(hasText("There are no problems."))
        assertEquals(DecisionState.DONE, state(event))
    }

    @Test
    fun anUnreadableDecisionCanBeMarkedAsHandled() {
        seedBank()
        turnOn()
        val event = arrive("Something else")
        awaitCount(DecisionState.UNMATCHED, 1)
        damageRow("event_decisions", "event_id", event)
        assertEquals(DecisionLookup.Unreadable, decision(event))
        openList("Not recognized", 1)

        tap("Mark as handled")
        tapInDialog("Mark as handled")

        await(hasText("Every notification looked at so far was recognized or ignored."))
        assertEquals(DecisionState.DONE, state(event))
    }

    @Test
    fun aDeletedNotificationLeavesNoRowBehind() {
        seedBank()
        turnOn()
        val event = arrive("Something else")
        awaitCount(DecisionState.UNMATCHED, 1)
        openList("Not recognized", 1)
        await(hasText("Something else"))

        runBlocking { container.events.delete(event) }

        await(hasText("Every notification looked at so far was recognized or ignored."))
    }

    /** The list as it is while the history answers [lookup] for its notification. */
    private fun show(shown: DecisionState, lookup: EventLookup) {
        val events = object : EventRepository by container.events {
            override suspend fun find(eventId: String): EventLookup = lookup
        }
        rule.runOnUiThread {
            val model = NotificationListViewModel(
                container.finance,
                container.processing,
                events,
                container.transactions.changes,
                shown,
            )
            rule.activity.setContent {
                BankRobberTheme { NotificationListScreen(model, {}, {}, {}, {}) }
            }
        }
    }

    @Test
    fun aRowWithoutItsNotificationSaysThatItWasDeletedAndCanBeHandled() {
        seedBank()
        turnOn()
        val event = arrive("Something else")
        awaitCount(DecisionState.UNMATCHED, 1)

        show(DecisionState.UNMATCHED, EventLookup.Missing)

        await(hasText("The notification was deleted."))
        tap("Mark as handled")
        tapInDialog("Mark as handled")
        await(hasText("Every notification looked at so far was recognized or ignored."))
        assertEquals(DecisionState.DONE, state(event))
    }

    @Test
    fun aRowWithAnUnreadableNotificationSaysSo() {
        seedBank()
        waiting()

        show(DecisionState.WAITING, EventLookup.Unreadable)

        await(hasText("The notification cannot be read."))
        await(hasText("Leave for manual use"))
    }
}
