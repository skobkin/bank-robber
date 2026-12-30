package skobkin.bankrobber.ui.finance.rules

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.OpenPoint
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Reason
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.transactions.LookupSnapshot
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.storage.UnreadableRule

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryComparisonTest {
    /** Recognizes texts with "Pay" and reads the amount. */
    private val saved = Bank.rule("Pay {booked}", conditions = listOf(Bank.contains("Pay")))

    private fun input(
        draft: Rule = saved,
        vararg rules: Rule = arrayOf(saved),
        complete: Boolean = true,
        lookups: LookupState = LookupState.NotConfigured,
        unreadable: List<UnreadableRule> = emptyList(),
    ) = ComparisonInput(
        RuleDraft.of(draft),
        RulesState.Ready(rules.map { StoredRule(it, 1) }, unreadable),
        Bank.catalog,
        complete,
        lookups,
    )

    private fun stored(seq: Int, text: String, packageName: String = Bank.APP, type: EventType = EventType.POSTED) =
        StoredEvent(
            seq.toLong(),
            Bank.event(text, id = "event-$seq").copy(packageName = packageName, type = type),
            "Privatecomment",
        )

    private fun snapshot(vararg events: StoredEvent, unreadable: Int = 0) =
        HistorySnapshot(events.toList(), unreadable, loading = false)

    private val history = MutableStateFlow(
        snapshot(stored(1, "Pay 100 \u20bd"), stored(2, "Hello"), stored(3, "Pay 5 \u20bd", "com.example.other")),
    )

    private var noted = 0

    private fun TestScope.comparison(
        earlier: Boolean = false,
        run: ComparisonRun = ::compare,
    ) = HistoryComparison(
        backgroundScope,
        history,
        StandardTestDispatcher(testScheduler),
        earlier,
        { noted++ },
        run,
    )

    private fun TestScope.ran(input: ComparisonInput): ComparisonResult {
        val comparison = comparison()
        comparison.show(input)
        comparison.start()
        runCurrent()
        return comparison.result()
    }

    private fun HistoryComparison.result() = (state.value as ComparisonState.Done).result

    private fun HistoryComparison.why() = (state.value as ComparisonState.Idle).why

    private fun ComparisonResult.of(change: Change) = differences[change].orEmpty().map { it.eventId }

    @Test
    fun everyTransitionBetweenOutcomesHasItsList() {
        // Rows are the outcome with the saved rules, columns that with the draft, both in the order of Outcome.
        val expected = listOf(
            // complete
            listOf(null, Change.CHANGED, Change.EXCLUDED, Change.LOST, Change.LOST, Change.ERROR),
            // review
            listOf(Change.CHANGED, null, Change.EXCLUDED, Change.LOST, Change.LOST, Change.ERROR),
            // excluded
            listOf(Change.NEW, Change.NEW, null, Change.OTHER, Change.OTHER, Change.ERROR),
            // unmatched
            listOf(Change.NEW, Change.NEW, Change.EXCLUDED, null, Change.OTHER, Change.ERROR),
            // skipped
            listOf(Change.NEW, Change.NEW, Change.EXCLUDED, Change.OTHER, null, Change.ERROR),
            // error
            listOf(Change.NEW, Change.NEW, Change.EXCLUDED, Change.OTHER, Change.OTHER, null),
        )
        val found = Outcome.entries.map { before ->
            Outcome.entries.map { after -> changeOf(Evaluation(before), Evaluation(after)) }
        }

        assertEquals(expected, found)
    }

    @Test
    fun openPointsThatDifferAreAChangeOfTheirValue() {
        fun open(vararg points: OpenPoint) = Evaluation(Outcome.REVIEW, openPoints = points.toList())
        val missing = OpenPoint(Reason.CONFLICT, Value.MERCHANT)

        assertEquals(emptySet<Value>(), changedValues(open(missing), open(missing.copy(rules = listOf(saved.id)))))
        assertNull(changeOf(open(missing), open(missing.copy(rules = listOf(saved.id)))))
        assertEquals(setOf(Value.MERCHANT), changedValues(open(), open(missing)))
        assertEquals(Change.CHANGED, changeOf(open(), open(missing)))
        assertEquals(Change.CHANGED, changeOf(open(), open(OpenPoint(Reason.TWO_INSTITUTIONS))))
    }

    @Test
    fun theRulesOfTheAppAreComparedWithTheDraftInTheirPlace() = runTest {
        // Also reads the merchant after the amount, and no longer needs "Pay".
        val draft = saved.copy(
            all = listOf(Bank.contains("\u20bd")),
            reads = listOf(Bank.read("{booked} at {merchant}")),
        )
        history.value = snapshot(
            stored(1, "Pay 100 \u20bd at Shop"),
            stored(2, "Spent 7 \u20bd at Cafe"),
            stored(3, "Pay later"),
            stored(4, "Hello"),
            stored(5, "Pay 5 \u20bd", "com.example.other"),
            stored(6, "Pay 100 \u20bd", type = EventType.REMOVED),
        )

        val result = ran(input(draft))

        assertEquals(5, result.compared)
        assertEquals(listOf("event-1"), result.of(Change.CHANGED))
        assertEquals(setOf(Value.MERCHANT), result.differences.getValue(Change.CHANGED).single().values)
        assertEquals(listOf("event-2"), result.of(Change.NEW))
        assertEquals(listOf("event-3"), result.of(Change.LOST))
        assertEquals(
            mapOf(Outcome.COMPLETE to 1, Outcome.REVIEW to 1, Outcome.UNMATCHED to 2, Outcome.SKIPPED to 1),
            result.before,
        )
        assertEquals(mapOf(Outcome.COMPLETE to 2, Outcome.UNMATCHED to 2, Outcome.SKIPPED to 1), result.after)
    }

    @Test
    fun anExclusionThatIsAddedShowsWhatItIgnores() = runTest {
        val exclusion = saved.copy(
            id = Bank.ruleId(2),
            purpose = Purpose.EXCLUSION,
            all = listOf(Bank.contains("100")),
            reads = emptyList(),
            values = Values(),
            currencyTokens = emptyMap(),
        )

        val result = ran(input(exclusion, saved))

        assertEquals(listOf("event-1"), result.of(Change.EXCLUDED))
    }

    @Test
    fun aSwitchedOffDraftCountsAsSwitchedOn() = runTest {
        val off = saved.copy(enabled = false)

        val result = ran(input(off, off))

        assertEquals(listOf("event-1"), result.of(Change.NEW))
    }

    @Test
    fun whatCannotBeCheckedSaysWhy() = runTest {
        val result = ran(input(complete = false))

        assertEquals(mapOf(Outcome.ERROR to 2), result.before)
        assertEquals(mapOf(Outcome.ERROR to 2), result.after)
        assertEquals(setOf(ErrorReason.INCOMPLETE_CATALOG), result.errors)
    }

    @Test
    fun aDraftThatMakesNoUsableRuleIsNotCompared() = runTest {
        val cases = mapOf(
            RuleDraft.of(saved).copy(packageName = " ") to Refusal.NO_APP,
            RuleDraft.of(saved).copy(institutionId = null) to Refusal.NO_INSTITUTION,
            RuleDraft.of(saved).copy(reads = listOf(Bank.read("{nonsense}"))) to Refusal.MISTAKES,
            // Compiled this would be read, but it cannot be saved.
            RuleDraft.of(saved).copy(
                signs = listOf(DraftSign("\u20bd", Bank.rub), DraftSign("\u20bd\u200b", Bank.usd)),
            ) to Refusal.MISTAKES,
        )
        for ((draft, refusal) in cases) {
            val comparison = comparison()
            comparison.show(input().copy(draft = draft))
            comparison.start()
            runCurrent()

            assertEquals(ComparisonState.Refused(refusal), comparison.state.value)
        }
    }

    @Test
    fun aRunThatFailsSaysOnlyThatItDid() = runTest {
        val comparison = comparison { _, _, _, _ -> error("Pay 100") }
        comparison.show(input())
        comparison.start()
        runCurrent()

        assertEquals(Idle.FAILED, comparison.why())
    }

    @Test
    fun cancellingBeforeTheRunStartsComparesNothing() = runTest {
        var ran = false
        val comparison = comparison { _, _, _, _ -> error("ran").also { ran = true } }
        comparison.show(input())
        comparison.start()

        comparison.cancel()
        runCurrent()

        assertEquals(Idle.CANCELLED, comparison.why())
        assertEquals(false, ran)
    }

    @Test
    fun cancellingInTheMiddleStopsTheRun() = runTest {
        history.value = snapshot(*Array(20) { stored(it, "Pay $it \u20bd") })
        var reached = 0
        lateinit var comparison: HistoryComparison
        comparison = comparison { input, events, checkpoint, progress ->
            compare(input, events, checkpoint) {
                progress(it)
                reached = it
                if (it == 5) comparison.cancel()
            }
        }
        comparison.show(input())
        comparison.start()
        runCurrent()

        assertEquals(Idle.CANCELLED, comparison.why())
        assertEquals(5, reached)
    }

    @Test
    fun cancellingWithTheLastNotificationLeavesNoResult() = runTest {
        lateinit var comparison: HistoryComparison
        comparison = comparison { input, events, checkpoint, progress ->
            compare(input, events, checkpoint, progress).also { comparison.cancel() }
        }
        comparison.show(input())
        comparison.start()
        runCurrent()

        assertEquals(Idle.CANCELLED, comparison.why())
    }

    private fun changes(): Map<String, ComparisonInput?> {
        val other = saved.copy(id = Bank.ruleId(9), name = "Other")
        return mapOf(
            "draft" to input().copy(draft = RuleDraft.of(saved).copy(name = "Renamed")),
            "rules" to input(saved, saved, other),
            "catalog" to input().copy(catalog = Bank.catalog.linkPackage(Bank.other, "com.example.other")),
            "completeness" to input(complete = false),
            "lists" to input(lookups = LookupState.Unavailable(null as LookupSnapshot?)),
            "not ready" to null,
        )
    }

    @Test
    fun aChangeOfAnInputDiscardsAFinishedComparison() = runTest {
        for ((what, changed) in changes()) {
            val comparison = comparison()
            comparison.show(input())
            comparison.start()
            runCurrent()
            comparison.result()

            comparison.show(changed)

            assertEquals(what, Idle.DISCARDED, comparison.why())
        }
    }

    @Test
    fun aChangeOfAnInputDuringARunDiscardsIt() = runTest {
        for ((what, changed) in changes()) {
            lateinit var comparison: HistoryComparison
            comparison = comparison { input, events, checkpoint, progress ->
                compare(input, events, checkpoint) {
                    progress(it)
                    if (it == 1) comparison.show(changed)
                }
            }
            comparison.show(input())
            comparison.start()
            runCurrent()

            assertEquals(what, Idle.DISCARDED, comparison.why())
        }
    }

    @Test
    fun theSameInputAgainAndNewNotificationsChangeNothing() = runTest {
        val comparison = comparison()
        comparison.show(input())
        comparison.start()
        runCurrent()
        val result = comparison.result()

        comparison.show(input())
        history.value = snapshot(stored(4, "Pay 1 \u20bd"), stored(1, "Pay 100 \u20bd"))
        runCurrent()

        assertEquals(result, comparison.result())
        assertEquals(1, result.arrivedSince(history.value))
    }

    @Test
    fun aLoadingHistoryIsWaitedFor() = runTest {
        history.value = HistorySnapshot(listOf(stored(1, "Pay 1 \u20bd")), loading = true)
        val comparison = comparison()
        comparison.show(input())
        comparison.start()
        runCurrent()

        val waiting = comparison.state.value as ComparisonState.Waiting
        assertEquals(1, waiting.read.value)

        history.value = snapshot(stored(1, "Pay 1 \u20bd"), stored(2, "Pay 2 \u20bd"))
        runCurrent()

        assertEquals(2, comparison.result().compared)
    }

    @Test
    fun aHistoryThatStoppedLoadingIsNotComparedUntilItGoesOn() = runTest {
        history.value = HistorySnapshot(listOf(stored(1, "Pay 1 \u20bd")), loading = true, stopped = true)
        val comparison = comparison()
        comparison.show(input())
        comparison.start()
        runCurrent()

        assertEquals(ComparisonState.Stopped, comparison.state.value)

        history.value = snapshot(stored(1, "Pay 1 \u20bd"), stored(2, "Pay 2 \u20bd"))
        runCurrent()

        assertEquals(2, comparison.result().compared)
    }

    @Test
    fun unreadableRecordsOfTheWholeHistoryAreCounted() = runTest {
        history.value = HistorySnapshot(
            listOf(stored(1, "Pay 1 \u20bd", "com.example.other")),
            unreadableCount = 4,
            loading = false,
            stopped = true,
        )

        val result = ran(input())

        assertEquals(0, result.compared)
        assertEquals(4, result.unreadable)
        assertTrue(result.stopped)
    }

    /** Every string that can be reached from [value] through its fields. */
    private fun strings(value: Any?, into: MutableList<String>) {
        when (value) {
            null, is Number, is Boolean, is Enum<*> -> Unit
            is String -> into += value
            is Map<*, *> -> value.forEach { strings(it.key, into); strings(it.value, into) }
            is Iterable<*> -> value.forEach { strings(it, into) }
            else -> {
                assertTrue(value.javaClass.name, value.javaClass.name.startsWith("skobkin."))
                value.javaClass.declaredFields
                    .filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
                    .forEach { field -> strings(field.apply { isAccessible = true }.get(value), into) }
            }
        }
    }

    @Test
    fun theResultHoldsNoTexts() = runTest {
        val draft = saved.copy(
            all = listOf(Bank.contains("\u20bd")),
            reads = listOf(Bank.read("{booked} at {merchant}")),
            name = "Secretname",
        )
        history.value = snapshot(stored(1, "Pay 100 \u20bd at Secretshop"), stored(2, "Spent 7 \u20bd at Secretcafe"))

        val result = ran(input(draft))
        val found = mutableListOf<String>().also { strings(result, it) }

        assertEquals(2, result.differences.values.sumOf { it.size })
        assertEquals(setOf("event-1", "event-2", Bank.APP), found.toSet())
    }

    @Test
    fun aFinishedRunIsNotedAndOneFromBeforeIsSaidToBeLost() = runTest {
        assertEquals(Idle.NONE, comparison().why())
        val comparison = comparison(earlier = true)
        assertEquals(Idle.LOST, comparison.why())

        comparison.show(input())
        assertEquals(Idle.LOST, comparison.why())
        comparison.start()
        assertEquals(0, noted)
        comparison.cancel()
        runCurrent()
        comparison.show(input().copy(draft = RuleDraft.of(saved).copy(packageName = "")))
        comparison.start()
        runCurrent()
        assertEquals(0, noted)

        comparison.show(input())
        comparison.start()
        runCurrent()
        assertEquals(1, noted)
    }

    @Test
    fun whatCanBeCheckedOnNeitherSideIsCounted() = runTest {
        assertEquals(2, ran(input(complete = false)).unchecked)
        assertEquals(0, ran(input()).unchecked)
    }

    @Test
    fun aDraftWithAnUnfinishedRowIsNotCompared() = runTest {
        val drafts = listOf(
            RuleDraft.of(saved).copy(defaults = listOf(DraftDefault())),
            RuleDraft.of(saved).copy(signs = listOf(DraftSign("\u20bd"))),
        )
        for (draft in drafts) {
            val comparison = comparison()
            comparison.show(input().copy(draft = draft))
            comparison.start()
            runCurrent()

            assertEquals(ComparisonState.Refused(Refusal.MISTAKES), comparison.state.value)
        }
    }

    @Test
    fun aDraftWithoutANameIsCompared() = runTest {
        assertEquals(2, ran(input().copy(draft = RuleDraft.of(saved).copy(name = ""))).compared)
    }

    @Test
    fun aRuleSavedForAnotherAppSaysSo() = runTest {
        val moved = saved.copy(packageName = "com.example.none")

        val result = ran(input(moved, saved))

        assertEquals(0, result.compared)
        assertTrue(result.savedForOtherApp)
        assertEquals(false, ran(input()).savedForOtherApp)
        assertEquals(false, ran(input(moved, saved.copy(id = Bank.ruleId(2)))).savedForOtherApp)
    }

    @Test
    fun anAccountInAnotherCurrencyIsNoOtherAmountWithoutOne() {
        val rule = saved.copy(reads = emptyList(), values = Values(type = TransactionType.EXPENSE, account = Bank.black))
        val event = Bank.event("Pay later")

        val before = Bank.evaluate(event, rule)
        val after = Bank.evaluate(event, rule.copy(values = rule.values.copy(account = Bank.dram)))

        assertEquals(setOf(Value.ACCOUNT), changedValues(before, after))
    }

    @Test
    fun aNewRunLeavesTheListsAsTheyWereAtFirst() = runTest {
        val comparison = comparison()
        comparison.show(input())
        comparison.start()
        runCurrent()

        comparison.toggle(Change.NEW)
        comparison.toggle(Change.LOST)
        comparison.toggle(Change.LOST)
        assertEquals(setOf(Change.NEW), (comparison.state.value as ComparisonState.Done).toggled)

        comparison.start()
        runCurrent()
        assertEquals(emptySet<Change>(), (comparison.state.value as ComparisonState.Done).toggled)
    }

    @Test
    fun anEntryThatAStoppedHistoryDoesNotHoldMayStillBeThere() {
        val unavailable = R.string.rules_comparison_entry_unavailable

        assertEquals(unavailable, missingEntryText(HistorySnapshot(loading = true, stopped = true)))
        assertEquals(unavailable, missingEntryText(HistorySnapshot(loading = false, stopped = true)))
        assertEquals(unavailable, missingEntryText(HistorySnapshot(unreadableCount = 1, loading = false)))
        assertEquals(R.string.loading, missingEntryText(HistorySnapshot()))
        assertEquals(R.string.loading, missingEntryText(HistorySnapshot(unreadableCount = 1)))
        assertEquals(R.string.rules_comparison_entry_deleted, missingEntryText(HistorySnapshot(loading = false)))
    }

    @Test
    fun nothingIsSaidToStayOnlyForWhatCouldBeChecked() {
        assertEquals(R.string.rules_comparison_nothing, unchangedText(compared = 3, unchecked = 0))
        assertEquals(R.string.rules_comparison_nothing_others, unchangedText(compared = 3, unchecked = 2))
        assertNull(unchangedText(compared = 3, unchecked = 3))
    }

    @Test
    fun openingFromTheEditorStartsOnlyWhereThereIsNothingToSee() = runTest {
        fun HistoryComparison.opened(): Boolean {
            val before = state.value
            startIfNew()
            val started = state.value is ComparisonState.Waiting && state.value != before
            runCurrent()
            return started
        }
        var fails = false
        val comparison = comparison(run = { input, events, checkpoint, progress ->
            check(!fails)
            compare(input, events, checkpoint, progress)
        })
        comparison.show(input())

        assertTrue("nothing yet", comparison.opened())
        assertEquals("a result", false, comparison.opened())
        comparison.show(input(complete = false))
        assertEquals("discarded", false, comparison.opened())

        history.value = HistorySnapshot()
        comparison.start()
        assertEquals("waiting", false, comparison.opened())
        comparison.cancel()
        assertTrue("cancelled", comparison.opened())
        history.value = HistorySnapshot(loading = true, stopped = true)
        runCurrent()
        assertEquals(ComparisonState.Stopped, comparison.state.value)
        assertTrue("stopped", comparison.opened())

        history.value = snapshot()
        runCurrent()
        comparison.show(input().copy(draft = RuleDraft.of(saved).copy(packageName = "")))
        comparison.start()
        runCurrent()
        assertTrue("refused", comparison.opened())

        comparison.show(input())
        fails = true
        comparison.start()
        runCurrent()
        assertEquals("failed", false, comparison.opened())

        assertEquals("lost", false, comparison(earlier = true).also { it.show(input()) }.opened())
    }
}
