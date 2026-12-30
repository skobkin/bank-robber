package skobkin.bankrobber.finance.rules

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import skobkin.bankrobber.export.JsonlExporter
import skobkin.bankrobber.finance.rules.SyntheticReplay.Expected
import skobkin.bankrobber.finance.rules.SyntheticReplay.balances
import skobkin.bankrobber.finance.rules.SyntheticReplay.bought
import skobkin.bankrobber.finance.rules.SyntheticReplay.catalog
import skobkin.bankrobber.finance.rules.SyntheticReplay.excluded
import skobkin.bankrobber.finance.rules.SyntheticReplay.fromBlack
import skobkin.bankrobber.finance.rules.SyntheticReplay.fromSavings
import skobkin.bankrobber.finance.rules.SyntheticReplay.line
import skobkin.bankrobber.finance.rules.SyntheticReplay.lines
import skobkin.bankrobber.finance.rules.SyntheticReplay.operations
import skobkin.bankrobber.finance.rules.SyntheticReplay.payment
import skobkin.bankrobber.finance.rules.SyntheticReplay.profile
import skobkin.bankrobber.finance.rules.SyntheticReplay.promotions
import skobkin.bankrobber.finance.rules.SyntheticReplay.proposals
import skobkin.bankrobber.finance.rules.SyntheticReplay.removals
import skobkin.bankrobber.finance.rules.SyntheticReplay.stored
import skobkin.bankrobber.finance.rules.SyntheticReplay.summaries
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.SideRole
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.ui.finance.rules.Change
import skobkin.bankrobber.ui.finance.rules.ComparisonInput
import skobkin.bankrobber.ui.finance.rules.ComparisonState
import skobkin.bankrobber.ui.finance.rules.Difference
import skobkin.bankrobber.ui.finance.rules.HistoryComparison
import skobkin.bankrobber.ui.finance.rules.RuleDraft
import java.io.ByteArrayOutputStream
import java.math.BigDecimal

class SyntheticReplayTest {
    private fun evaluated(event: CapturedEvent, rules: List<Rule> = profile) =
        evaluate(event, CompiledRules.of(rules), catalog, true, LookupState.NotConfigured)

    private fun same(expected: String?, actual: BigDecimal?) =
        if (expected == null) assertNull(actual) else assertEquals("$actual", 0, BigDecimal(expected).compareTo(actual))

    private fun check(at: String, expected: Expected, result: Evaluation) {
        assertEquals("$at ${result.openPoints}", Outcome.COMPLETE, result.outcome)
        assertEquals(at, emptyList<OpenPoint>(), result.openPoints)
        val transaction = result.proposal!!
        assertEquals(at, expected.type, transaction.type)
        assertEquals(at, expected.account, transaction.primary.accountId)
        same(expected.amount, transaction.primary.money.amount)
        assertEquals(at, expected.currency, transaction.primary.money.currencyId)
        assertEquals(at, expected.to, transaction.destination.accountId)
        same(expected.amount.takeIf { expected.to != null }, transaction.destination.money.amount)
        assertEquals(at, expected.currency.takeIf { expected.to != null }, transaction.destination.money.currencyId)
        same(expected.original?.first, transaction.original.amount)
        assertEquals(at, expected.original?.second, transaction.original.currencyId)
        assertEquals(at, expected.settlement, transaction.settlement)
        assertEquals(at, expected.merchant, transaction.merchant)
        if (expected.to != null) {
            fun kinds(value: Value) = result.origins.getValue(value).map { it.kind }
            assertEquals(at, listOf(OriginKind.DEFAULT), kinds(Value.TO_ACCOUNT))
            assertEquals(at, listOf(OriginKind.COPIED), kinds(Value.RECEIVED))
        }
    }

    /** Every amount an evaluation names, as a value or as a possible one. */
    private fun amounts(result: Evaluation): List<BigDecimal> {
        val proposed = result.proposal?.let {
            listOfNotNull(it.primary.money.amount, it.destination.money.amount, it.original.amount)
        }.orEmpty()
        return proposed + result.openPoints.flatMap { it.candidates }
            .mapNotNull { (it as? Candidate.Amount)?.amount }
    }

    private fun noBalance(result: Evaluation) =
        assertEquals(emptyList<BigDecimal>(), amounts(result).filter { a -> balances.any { it.compareTo(a) == 0 } })

    @Test
    fun theAdapterLosesNothingOfAnExportLine() {
        assertEquals(33, lines.size)
        val written = ByteArrayOutputStream()
        JsonlExporter.write(stored, written)
        assertEquals(lines, written.toByteArray().decodeToString().removeSuffix("\n").split("\n"))
    }

    @Test
    fun everyLineEndsAsExpected() {
        val results = stored.map { evaluated(it.event) }

        results.forEachIndexed { index, result ->
            val number = index + 1
            val at = "line $number"
            noBalance(result)
            when (number) {
                in proposals -> check(at, proposals.getValue(number), result)
                in excluded -> {
                    assertEquals(at, Outcome.EXCLUDED, result.outcome)
                    assertEquals(at, listOf(excluded.getValue(number).id), result.excluding)
                }
                else -> {
                    assertEquals(at, Outcome.SKIPPED, result.outcome)
                    val why = if (number in removals) SkipReason.REMOVAL else SkipReason.GROUP_SUMMARY
                    assertEquals(at, why, result.skipped)
                    assertEquals(at, number in summaries, number !in removals)
                }
            }
        }
        assertEquals(
            mapOf(Outcome.COMPLETE to 5, Outcome.EXCLUDED to 6, Outcome.SKIPPED to 22),
            results.groupingBy { it.outcome }.eachCount(),
        )
    }

    @Test
    fun aTransferWithoutADestinationAsksForIt() {
        for ((number, rule) in listOf(1 to fromSavings, 2 to fromBlack)) {
            val result = evaluated(line(number), listOf(fromSavings, fromBlack, payment))
            assertEquals(Outcome.REVIEW, result.outcome)
            assertEquals(
                setOf(
                    Issue.MissingAccount(SideRole.DESTINATION),
                    Issue.MissingAmount(SideRole.DESTINATION),
                    Issue.MissingCurrency(SideRole.DESTINATION),
                ),
                result.openPoints.map { it.issue }.toSet(),
            )
            assertEquals(List(3) { Reason.ISSUE }, result.openPoints.map { it.reason })
            val transaction = result.proposal!!
            assertEquals(rule.values.account, transaction.primary.accountId)
            same(proposals.getValue(number).amount, transaction.primary.money.amount)
            assertNull(transaction.destination.accountId)
            assertNull(transaction.destination.money.amount)
            noBalance(result)
        }
    }

    @Test
    fun withoutTheExclusionsTheSameNotificationsAreUnmatched() {
        val outcomes = excluded.keys.associateWith { evaluated(line(it), operations).outcome }
        assertEquals(excluded.keys.associateWith { Outcome.UNMATCHED }, outcomes)
    }

    @Test
    fun aRemovedPurchaseReadsAsPostedOne() {
        val clones = mapOf(
            10 to bought("67500.00", "135" to usd, "SAMPLE* PLAN"),
            11 to bought("12084.72", "9120" to Bank.amd, "SHOP .XX"),
            13 to bought("7579.00", "5720" to Bank.amd, "DEMO LLC"),
        )
        for ((number, expected) in clones) {
            val removed = line(number)
            val posted = removed.copy(
                id = "posted-$number",
                type = EventType.POSTED,
                removalReason = null,
                capturedAt = removed.postTime + 370,
            )
            val result = evaluated(posted)
            check("line $number", expected, result)
            noBalance(result)
        }
    }

    @Test
    fun eventsWithOneKeyAndTextAreEvaluatedEachByItself() {
        for (group in listOf(listOf(16, 18, 19), listOf(26, 29, 30))) {
            val events = group.map(::line)
            assertEquals(1, events.map { it.key to it.text }.distinct().size)
            assertEquals(3, events.map { it.postTime }.distinct().size)
            assertEquals(if (16 in group) 1 else 3, events.map { it.notificationWhen }.distinct().size)
            assertEquals(List(3) { Outcome.EXCLUDED }, events.map { evaluated(it).outcome })
        }
    }

    @Test
    fun twoEqualPurchasesAreTwoProposals() {
        val first = line(22)
        val second = first.copy(
            id = "another",
            key = "another key",
            capturedAt = first.capturedAt + 60_000,
            postTime = first.postTime + 60_000,
            notificationWhen = first.notificationWhen + 60_000,
        )
        val results = listOf(first, second).map { evaluated(it) }
        results.forEach { check("line 22", proposals.getValue(22), it) }
        assertNotEquals(results[0].proposal!!.id, results[1].proposal!!.id)
    }

    @Test
    fun theOrderOfRulesAndEventsNeverMatters() {
        val events = stored.map { it.event }
        val expected = events.map { evaluated(it) }
        assertEquals(expected, events.reversed().map { evaluated(it, profile.reversed()) }.reversed())
        // The rules are put in the order of their IDs, so give them other ones.
        val renumbered = profile.asReversed().mapIndexed { index, rule -> rule.copy(id = Bank.ruleId(index + 11)) }
        val other = events.map { evaluated(it, renumbered) }
        assertEquals(expected.map { it.outcome to it.proposal }, other.map { it.outcome to it.proposal })
    }

    /**
     * The comparison is given notifications, rules and a catalog, and no repository, so it has nothing to
     * write to.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theHistoryIsComparedWithADraft() = runTest {
        val history = MutableStateFlow(HistorySnapshot(stored.asReversed(), loading = false))

        fun compared(draft: Rule, saved: List<Rule>) = HistoryComparison(
            backgroundScope, history, StandardTestDispatcher(testScheduler), false, {},
        ).let { comparison ->
            val rules = RulesState.Ready(saved.map { StoredRule(it, 1) })
            comparison.show(ComparisonInput(RuleDraft.of(draft), rules, catalog, true, LookupState.NotConfigured))
            comparison.start()
            runCurrent()
            (comparison.state.value as ComparisonState.Done).result
        }

        // The draft loses the destination of line 1.
        val bankResult = compared(fromSavings, profile)
        assertEquals(9, bankResult.compared)
        assertEquals(mapOf(Outcome.COMPLETE to 3, Outcome.SKIPPED to 6), bankResult.before)
        assertEquals(mapOf(Outcome.COMPLETE to 2, Outcome.REVIEW to 1, Outcome.SKIPPED to 6), bankResult.after)
        assertEquals(mapOf(Change.CHANGED to listOf(line(1).id)), bankResult.differences.ids())

        // The draft adds the exclusion of the promotions.
        val walletResult = compared(promotions, profile - promotions)
        assertEquals(24, walletResult.compared)
        assertEquals(
            mapOf(Outcome.COMPLETE to 2, Outcome.EXCLUDED to 3, Outcome.UNMATCHED to 3, Outcome.SKIPPED to 16),
            walletResult.before,
        )
        assertEquals(
            mapOf(Outcome.COMPLETE to 2, Outcome.EXCLUDED to 6, Outcome.SKIPPED to 16),
            walletResult.after,
        )
        assertEquals(
            setOf(16, 18, 19).map { line(it).id }.toSet(),
            walletResult.differences.ids().getValue(Change.EXCLUDED).toSet(),
        )
        assertEquals(setOf(Change.EXCLUDED), walletResult.differences.keys)
    }

    private fun <K> Map<K, List<Difference>>.ids() =
        mapValues { (_, list) -> list.map { it.eventId } }
}
