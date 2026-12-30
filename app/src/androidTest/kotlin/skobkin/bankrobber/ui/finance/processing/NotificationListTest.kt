package skobkin.bankrobber.ui.finance.processing

import androidx.activity.compose.setContent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.storage.DecisionEntry
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.DecisionPage
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StorageProblem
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
        // It leaves the list as waiting, and is decided a moment later.
        awaitThat { state(event) == DecisionState.UNMATCHED }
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

    private fun showList(
        shown: DecisionState,
        processing: ProcessingRepository = container.processing,
        events: EventRepository = container.events,
        changes: StateFlow<Long> = container.transactions.changes,
    ) {
        rule.runOnUiThread {
            val model = NotificationListViewModel(container.finance, processing, events, changes, shown)
            rule.activity.setContent {
                BankRobberTheme { NotificationListScreen(model, {}, {}, {}, {}) }
            }
        }
    }

    /** The history while it answers [lookup] for every notification. */
    private fun answering(lookup: EventLookup) = object : EventRepository by container.events {
        override suspend fun find(eventId: String): EventLookup = lookup
    }

    /** A rule that cannot be read makes a problem of [PURCHASE]. */
    private fun problem(): String {
        seedBank()
        val broken = save(cardPurchase())
        damage(FinanceStore.databaseFile(app), "rules", broken.value)
        turnOn()
        val event = arrive(PURCHASE)
        awaitCount(DecisionState.PROBLEM, 1)
        return event
    }

    @Test
    fun aRowWithoutItsNotificationSaysThatItWasDeletedAndCanBeHandled() {
        seedBank()
        turnOn()
        val event = arrive("Something else")
        awaitCount(DecisionState.UNMATCHED, 1)

        showList(DecisionState.UNMATCHED, events = answering(EventLookup.Missing))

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

        showList(DecisionState.WAITING, events = answering(EventLookup.Unreadable))

        await(hasText("The notification cannot be read."))
        await(hasText("Leave for manual use"))
    }

    @Test
    fun aRowWhoseNotificationCannotBeReadNowIsNotOfferedToBeHandled() {
        seedBank()
        turnOn()
        arrive("Something else")
        awaitCount(DecisionState.UNMATCHED, 1)

        showList(DecisionState.UNMATCHED, events = answering(EventLookup.Unavailable))

        await(hasText("The notification cannot be read right now."))
        rule.onNode(hasText("Mark as handled")).assertDoesNotExist()
    }

    @Test
    fun whileProcessingIsStoppedNothingIsSaidToBeOff() {
        seedBank()
        waiting()
        val processing = FixedProcessing(ProcessingState.Damaged)

        showList(DecisionState.WAITING, processing)

        await(hasText("Processing is stopped: the settings are damaged."))
        rule.onNode(hasText("Waits", substring = true)).assertDoesNotExist()
        rule.onNode(hasText("noted about this notification", substring = true)).assertDoesNotExist()
        processing.state.value = ProcessingState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
        await(hasText("Background processing cannot be read now."))
    }

    @Test
    fun tryingAgainWhilePausedSaysThatProblemsOnlyMoveToWaiting() {
        problem()
        openList("Problems", 1)
        await(hasText("One whose app is no longer linked is ended.", substring = true))
        rule.onNode(hasText("only move to Waiting", substring = true)).assertDoesNotExist()

        change { it.copy(paused = true) }

        await(hasText("Processing is paused or off now, so they only move to Waiting.", substring = true))
    }

    @Test
    fun aNotificationThatChangedSinceItWasShownIsNotMarked() {
        val event = problem()
        // The list is not told of writes, so it shows what was there before.
        showList(DecisionState.PROBLEM, changes = MutableStateFlow(0L))
        tap("Mark as handled")
        await(isDialog())
        val row = (container.rules.state.value as RulesState.Ready).unreadable.single().row
        runBlocking {
            container.rules.deleteUnreadable(row)
            container.processing.processPending()
        }
        awaitCount(DecisionState.UNMATCHED, 1)

        tapInDialog("Mark as handled")

        await(hasText("changed meanwhile, so nothing was done", substring = true))
        assertEquals(DecisionState.UNMATCHED, state(event))
        tapInDialog("OK")
        await(hasText("There are no problems."))
    }

    @Test
    fun unreadableNotificationsWithoutARecordCanBeTriedAgainAndHandled() {
        seedBank()
        val calls = mutableListOf<String>()
        val processing = object : FixedProcessing(ProcessingState.Ready(unreadableWithoutId = 2)) {
            override suspend fun retryUnreadable(): Boolean {
                calls += "retry"
                return true
            }

            override suspend fun processPending() {
                calls += "process"
            }

            override suspend fun markHandled(eventId: String?) {
                calls += "handled $eventId"
            }
        }
        showList(DecisionState.PROBLEM, processing)
        await(hasText("2 notifications cannot be read and have no record of their own."))

        tap("Try again")
        awaitThat { calls.size == 2 }
        tap("Mark as handled")
        tapInDialog("Mark as handled")

        awaitThat { calls.size == 3 }
        assertEquals(listOf("retry", "process", "handled null"), calls)
    }

    @Test
    fun aQuestionAboutNotificationsWithoutARecordGoesAwayWithThem() {
        seedBank()
        val processing = FixedProcessing(ProcessingState.Ready(unreadableWithoutId = 1))
        showList(DecisionState.PROBLEM, processing)
        tap("Mark as handled")
        await(isDialog())

        processing.state.value = ProcessingState.Ready()
        awaitGone(isDialog())
        processing.state.value = ProcessingState.Ready(unreadableWithoutId = 1)

        await(hasText("Mark as handled"))
        rule.waitForIdle()
        rule.onNode(isDialog()).assertDoesNotExist()
    }

    /** Rows without a notification, as many as [entries] holds, in the pages that are asked for. */
    private inner class Listed(var entries: List<DecisionEntry>) : FixedProcessing(ProcessingState.Ready()) {
        override suspend fun page(state: DecisionState, after: Long?, limit: Int): DecisionPage {
            val from = after?.toInt() ?: 0
            val to = minOf(from + limit, entries.size)
            return DecisionPage(entries.subList(from, to), to.toLong().takeIf { to < entries.size })
        }
    }

    private fun entries(count: Int) = List(count) {
        DecisionEntry("event-$it", DecisionLookup.Found(DecisionState.UNMATCHED, 1, Decision()))
    }

    @Test
    fun aQuestionAboutARowGoesAwayWithIt() {
        seedBank()
        val processing = Listed(entries(1))
        val changes = MutableStateFlow(0L)
        showList(DecisionState.UNMATCHED, processing, answering(EventLookup.Missing), changes)
        tap("Mark as handled")
        await(isDialog())

        processing.entries = emptyList()
        changes.value = 1
        awaitGone(isDialog())
        processing.entries = entries(1)
        changes.value = 2

        await(hasText("The notification was deleted."))
        rule.waitForIdle()
        rule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun aLongListShowsTheRestOnRequest() {
        seedBank()
        val processing = Listed(entries(60))
        lateinit var model: NotificationListViewModel
        rule.runOnUiThread {
            model = NotificationListViewModel(
                container.finance,
                processing,
                answering(EventLookup.Missing),
                container.transactions.changes,
                DecisionState.UNMATCHED,
            )
        }
        show { NotificationListScreen(model, {}, {}, {}, {}) }
        awaitThat { model.rows?.size == 50 }

        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Show more"))
        tap("Show more")

        awaitThat { model.rows?.size == 60 }
        awaitGone(hasText("Show more"))
    }

    @Test
    fun aBrokenRuleIsTheOneThatOpens() {
        seedBank()
        save(cardPurchase())
        val broken = save(exclusion())
        val decision = Decision(reasons = listOf("INVALID_RULE"), rules = listOf(broken.value))
        val processing = object : FixedProcessing(
            ProcessingState.Ready(counts = mapOf(DecisionState.PROBLEM to 1)),
        ) {
            override suspend fun page(state: DecisionState, after: Long?, limit: Int) = DecisionPage(
                listOf(DecisionEntry("event", DecisionLookup.Found(DecisionState.PROBLEM, 1, decision))),
                null,
            )
        }
        showApp(watched(processing))
        openList("Problems", 1)

        tap("Open the rule")

        await(hasText("Declined payments"))
        rule.onNode(hasText("Card purchase", substring = true)).assertDoesNotExist()
    }

    @Test
    fun tryingAgainSaysThatWhatBelongsToAnInstitutionThatIsOffOnlyMovesToWaiting() {
        val other = InstitutionId.random()
        seedBank()
        seed { it.addInstitution(other, "Other Bank", null).linkPackage(other, "com.example.other") }
        val settings = ProcessingSettings(default = ProcessingMode.PREPARE)
        val processing = FixedProcessing(ProcessingState.Ready(settings, unreadableWithoutId = 1))
        showList(DecisionState.PROBLEM, processing)
        val held = hasText("What belongs to an institution that is off only moves to Waiting.")
        await(hasText("Try again"))
        rule.onNode(held).assertDoesNotExist()

        processing.state.value = ProcessingState.Ready(
            settings.copy(institutions = mapOf(other to ProcessingMode.OFF)),
            unreadableWithoutId = 1,
        )

        await(held)
    }

    @Test
    fun rowsThatCannotBeReadNowCanBeReadAgain() {
        seedBank()
        turnOn()
        arrive("Something else")
        awaitCount(DecisionState.UNMATCHED, 1)
        var lookup: EventLookup = EventLookup.Unavailable
        val events = object : EventRepository by container.events {
            override suspend fun find(eventId: String): EventLookup = lookup
        }
        // Nothing but the button reads the list again.
        showList(DecisionState.UNMATCHED, events = events, changes = MutableStateFlow(0L))
        await(hasText("The notification cannot be read right now."))

        lookup = EventLookup.Missing
        tap("Retry")

        await(hasText("The notification was deleted."))
        rule.onNode(hasText("Retry")).assertDoesNotExist()
    }
}
