package skobkin.bankrobber.ui.finance.rules

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.UnusedReason
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.storage.UnreadableRule

@OptIn(ExperimentalCoroutinesApi::class)
class RulePreviewTest {
    private val rule = Bank.rule("Pay {booked}")

    private fun input(
        draft: RuleDraft = RuleDraft.of(rule),
        vararg saved: skobkin.bankrobber.finance.rules.Rule,
        unreadable: List<UnreadableRule> = emptyList(),
        text: String = "Pay 100 \u20bd",
        comment: String? = null,
    ) = PreviewInput(
        draft,
        Bank.event(text),
        comment,
        RulesState.Ready(saved.map { StoredRule(it, 1) }, unreadable),
        Bank.catalog,
        catalogComplete = true,
        LookupState.NotConfigured,
    )

    private fun made(input: PreviewInput) = preview(input) {}

    @Test
    fun aDraftIsEvaluatedAloneAndAmongTheOtherRules() {
        val exclusion = rule.copy(
            id = Bank.ruleId(2),
            purpose = Purpose.EXCLUSION,
            reads = emptyList(),
            values = skobkin.bankrobber.finance.rules.Values(),
            currencyTokens = emptyMap(),
            all = listOf(Bank.contains("Pay")),
        )

        val result = made(input(saved = arrayOf(exclusion)))

        assertEquals(Outcome.COMPLETE, result.alone!!.outcome)
        assertEquals(Outcome.EXCLUDED, result.together!!.outcome)
    }

    @Test
    fun theDraftTakesThePlaceOfItsSavedVersion() {
        val saved = rule.copy(all = listOf(Bank.contains("Never")))

        val result = made(input(saved = arrayOf(saved)))

        assertEquals(listOf(rule.id), result.together!!.matched)
        assertEquals(Outcome.COMPLETE, result.together!!.outcome)
    }

    @Test
    fun aSwitchedOffDraftIsTestedAsIfItWereOn() {
        val result = made(input(RuleDraft.of(rule).copy(enabled = false)))

        assertEquals(Outcome.COMPLETE, result.alone!!.outcome)
        assertTrue(result.together!!.unused.none { it.reason == UnusedReason.DISABLED })
    }

    @Test
    fun anUnreadableRuleOfTheSourceCountsTogetherButNotAlone() {
        val result = made(input(unreadable = listOf(UnreadableRule(1, Bank.id))))

        assertEquals(Outcome.COMPLETE, result.alone!!.outcome)
        assertEquals(Outcome.ERROR, result.together!!.outcome)
    }

    @Test
    fun theSavedCommentIsNotReadByTheRules() {
        val paying = RuleDraft.of(rule.copy(all = listOf(Bank.contains("Pay"))))

        val result = made(input(paying, text = "Hello", comment = "Pay 100 \u20bd"))

        assertEquals(Outcome.UNMATCHED, result.alone!!.outcome)
        assertEquals(Outcome.UNMATCHED, result.together!!.outcome)
    }

    @Test
    fun withoutASampleThereAreOnlyTheErrors() {
        val result = made(input(RuleDraft.of(rule).copy(name = "")).copy(event = null))

        assertEquals(1, result.errors.size)
        assertNull(result.alone)
        assertNull(result.together)
    }

    private class Runs(scope: TestScope) {
        val started = mutableListOf<PreviewInput>()
        val preview = RulePreview(scope.backgroundScope, StandardTestDispatcher(scope.testScheduler)) { input, check ->
            started += input
            check()
            PreviewResult(input, emptyList())
        }
    }

    @Test
    fun aPreviewIsMadeOnceAfterAPauseInTyping() = runTest {
        val runs = Runs(this)
        val last = input(RuleDraft.of(rule).copy(name = "abc"))

        runs.preview.show(input(RuleDraft.of(rule).copy(name = "a")))
        advanceTimeBy(100)
        runs.preview.show(last)
        advanceTimeBy(100)
        assertEquals(emptyList<PreviewInput>(), runs.started)
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(listOf(last), runs.started)
        assertEquals(last, runs.preview.result.value!!.input)
    }

    @Test
    fun aNewInputStopsTheRunOfTheOldOne() = runTest {
        val old = input()
        val new = input(text = "Pay 200 \u20bd")
        var stopped = false
        lateinit var preview: RulePreview
        preview = RulePreview(backgroundScope, StandardTestDispatcher(testScheduler)) { input, checkpoint ->
            if (input == old) {
                // As typed while the old run is under way.
                preview.show(new)
                try {
                    checkpoint()
                } catch (e: CancellationException) {
                    stopped = true
                    throw e
                }
            }
            PreviewResult(input, emptyList())
        }

        preview.show(old)
        advanceTimeBy(1_000)
        runCurrent()

        assertTrue(stopped)
        assertEquals(new, preview.result.value!!.input)
    }

    @Test
    fun theResultOfAnOldSampleIsNotShown() = runTest {
        val runs = Runs(this)
        runs.preview.show(input())
        advanceTimeBy(1_000)
        assertEquals(1, runs.started.size)

        runs.preview.show(input(text = "Pay 200 \u20bd"))

        assertNull(runs.preview.result.value)
        runs.preview.show(null)
        advanceTimeBy(1_000)
        assertNull(runs.preview.result.value)
        assertEquals(1, runs.started.size)
    }

    @Test
    fun aRunThatFailsSaysOnlyThatItDid() = runTest {
        val preview = RulePreview(backgroundScope, StandardTestDispatcher(testScheduler)) { _, _ ->
            error("Pay 100")
        }

        preview.show(input())
        advanceTimeBy(1_000)
        runCurrent()

        assertTrue(preview.result.value!!.failed)
    }
}
