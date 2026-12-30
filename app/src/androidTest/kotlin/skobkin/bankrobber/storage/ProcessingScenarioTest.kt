package skobkin.bankrobber.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.SyntheticReplay
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.rules.black
import skobkin.bankrobber.finance.rules.gold
import skobkin.bankrobber.finance.rules.kzt
import skobkin.bankrobber.finance.rules.rub
import skobkin.bankrobber.finance.rules.savings
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import java.math.BigDecimal

/** The acceptance scenarios about what becomes of notifications, by their IDs. */
@RunWith(AndroidJUnit4::class)
internal class ProcessingScenarioTest : ProcessingTestBase() {
    private val bank = SyntheticReplay.bank
    private val wallet = SyntheticReplay.wallet

    private suspend fun Open.corpus() = (1..SyntheticReplay.lines.size).map { record(it) }

    private suspend fun Open.assertProposed(line: Int) {
        val expected = SyntheticReplay.proposals.getValue(line)
        val transaction = one(SyntheticReplay.line(line))
        assertEquals("$line", expected.type, transaction.type)
        assertEquals("$line", expected.account, transaction.primary.accountId)
        assertEquals("$line", 0, transaction.primary.money.amount!!.compareTo(BigDecimal(expected.amount)))
        assertEquals("$line", expected.currency, transaction.primary.money.currencyId)
        assertEquals("$line", expected.to, transaction.destination.accountId)
        assertEquals("$line", expected.original?.second, transaction.original.currencyId)
        assertEquals("$line", expected.settlement, transaction.settlement)
        assertEquals("$line", expected.merchant, transaction.merchant)
        assertEquals("$line", Review.NEEDS_REVIEW, transaction.review)
    }

    /** S01 */
    @Test
    fun theCorpusAfterOptInCreatesItsFiveTransactionsOnce() = test {
        var open = started()
        val events = open.corpus()
        assertEquals(5, open.run().created())
        assertEquals(emptyList<Committed>(), open.run())
        open = restart(open)
        assertEquals(emptyList<Committed>(), open.run())

        assertEquals(5, open.all().size)
        assertEquals(5, links().size)
        SyntheticReplay.proposals.keys.forEach { open.assertProposed(it) }
        for ((line, rule) in SyntheticReplay.excluded) {
            val decision = open.decision(events[line - 1])
            assertEquals("EXCLUDED", decision.result)
            assertEquals(listOf(rule.id.value), decision.rules)
        }
        val reasons = events.indices.map { open.decision(events[it]).reasons }
        assertEquals(17, reasons.count { it == listOf("REMOVAL") })
        assertEquals(5, reasons.count { it == listOf("GROUP_SUMMARY") })
        assertEquals(mapOf(DecisionState.DONE to 33), open.ready.counts)
    }

    /** S02 */
    @Test
    fun theCorpusFromBeforeTheOptInCreatesNothing() = test {
        val open = stocked()
        open.corpus()
        open.switch(on())
        assertEquals(0, open.run().size + open.run().size)
        assertTrue(open.all().isEmpty())
        assertTrue(rows().isEmpty())
    }

    /** S03 */
    @Test
    fun theDefaultAndTheOverridesOfTheBanksDecide() = test {
        suspend fun createdWith(settings: ProcessingSettings): List<Int> {
            fresh()
            val open = stocked()
            open.switch(settings)
            val lines = listOf(1, 14, 22, 27)
            val events = lines.map { open.record(it) }
            open.run()
            return lines.filterIndexed { index, _ -> open.of(events[index]).isNotEmpty() }
        }
        val onlyWallet = ProcessingSettings(institutions = mapOf(wallet to ProcessingMode.PREPARE))
        assertEquals(listOf(22, 27), createdWith(onlyWallet))
        val allButWallet = ProcessingSettings(ProcessingMode.PREPARE, mapOf(wallet to ProcessingMode.OFF))
        assertEquals(listOf(1, 14), createdWith(allButWallet))
    }

    /** S06 */
    @Test
    fun withoutTheExclusionsTheNoiseIsUnrecognized() = test {
        val open = stocked(rules = SyntheticReplay.operations)
        open.switch(on())
        val events = SyntheticReplay.excluded.keys.map { open.record(it) }
        assertEquals(0, open.run().created())
        assertEquals(events.associate { it.id to DecisionState.UNMATCHED }, rows())
        assertEquals("UNMATCHED", open.decision(events.first()).result)
    }

    /** S07 */
    @Test
    fun removalsAndSummariesNeverBecomeATransaction() = test {
        val open = started()
        listOf(3, 5, 10, 11, 12, 13, 23, 28).forEach { open.record(it) }
        assertEquals(0, open.run().size)
        assertEquals(8, rows().values.count { it == DecisionState.DONE })
        open.run()
        assertTrue(open.all().isEmpty())
    }

    /** S11 */
    @Test
    fun twoEqualPurchasesAreTwoTransactions() = test {
        for (offset in listOf(8_000L, 0L)) {
            fresh()
            val open = started()
            val first = open.record(22)
            val second = open.record(clone(first, offset))
            assertEquals(2, open.run().created())
            assertEquals(Committed.Handled, open.commit(first.id))
            assertEquals(Committed.Handled, open.commit(second.id))
            assertEquals(2, open.all().map { it.id }.distinct().size)
            assertEquals(2, links().size)
        }
    }

    private val revised = "Покупка: 3 800 AMD (5 045,70 ₸)\nDEMO TEL\nДоступно: 470 745,23 ₸"

    /** S12 */
    @Test
    fun aRevisedAmountIsAPossibleUpdateAndLinkingItChangesNothing() = test {
        val open = started()
        val first = open.record(22)
        open.run()
        val later = open.record(clone(first, 40_000, key = first.key, keepWhen = true, body = revised))
        assertEquals(listOf<Committed>(Committed.Decided(DecisionState.TASK)), open.run())
        val task = open.decision(later)
        assertEquals(listOf(Decision.POSSIBLE_UPDATE), task.reasons)
        assertEquals(listOf(first.id), task.related)
        val item = open.processing.item(later.id)
        assertEquals(listOf(first.id, later.id), item.alerts.map { it.eventId })
        assertEquals(1, item.alerts.first().links.size)

        val before = open.one(first)
        val revision = (open.transactions.find(before.id) as TransactionLookup.Found).stored.revision
        open.processing.linkEvidence(setOf(later.id), before.id, revision)
        assertEquals(2, links().size)
        assertEquals(before, open.one(later))
        assertEquals(DecisionState.DONE, state(later))
        assertEquals(Committed.Handled, open.commit(later.id))
        assertEquals(1, open.all().size)
    }

    /** S13 */
    @Test
    fun aKeyUsedAgainAfterItsRemovalIsAnotherPurchase() = test {
        val open = started()
        val first = open.record(22)
        open.record(25)
        open.record(clone(first, 240_000, key = first.key))
        assertEquals(2, open.run().created())
        assertEquals(2, links().size)
    }

    /** S14 */
    @Test
    fun aCallbackRepeatedWithAnotherIdAsksAndEitherAnswerStays() = test {
        for (separately in listOf(true, false)) {
            fresh()
            var open = started()
            val first = open.record(22)
            val again = open.record(clone(first, 600, key = first.key, keepWhen = true, keepPostTime = true))
            val done = open.run()
            assertEquals(1, done.created())
            assertEquals(DecisionState.TASK, state(again))
            if (separately) {
                open.save(open.proposal(again), again)
            } else {
                open.processing.dismiss(setOf(again.id))
                assertEquals(listOf(Decision.DISMISSED), open.decision(again).reasons.takeLast(1))
            }
            open = restart(open)
            assertEquals(emptyList<Committed>(), open.run())
            assertEquals(if (separately) 2 else 1, open.all().size)
            assertEquals(mapOf(DecisionState.DONE to 2), open.ready.counts)
        }
    }

    /** S15 */
    @Test
    fun aSecondAlertAboutATransferOffersItAndLinksOnlyWhenAsked() = test {
        val open = started()
        val first = open.record(1)
        open.run()
        val second = open.record(clone(first, 90_000))
        assertEquals(listOf<Committed>(Committed.Decided(DecisionState.TASK)), open.run())
        assertEquals(listOf(Decision.POSSIBLE_COUNTERPART), open.decision(second).reasons)
        val offered = open.processing.counterparts(open.proposal(second))
        val transfer = open.one(first)
        assertEquals(listOf(transfer), offered.entries.map { (it as TransactionEntry.Readable).stored.transaction })
        assertEquals(DecisionState.TASK, state(second))
        open.processing.linkEvidence(setOf(second.id), transfer.id, 1)
        assertEquals(1, open.all().size)
        assertEquals(2, links().size)
    }

    /** S15 */
    @Test
    fun ofTwoPlausibleTransfersNoneIsChosen() = test {
        val open = stocked()
        val first = open.record(1)
        repeat(2) { open.save(open.proposal(first)) }
        open.switch(on())
        val later = open.record(clone(first, 90_000))
        assertEquals(listOf<Committed>(Committed.Decided(DecisionState.TASK)), open.run())
        assertEquals(2, open.processing.counterparts(open.proposal(later)).entries.size)
        assertTrue(links().isEmpty())
        assertEquals(2, open.all().size)
    }

    /** S16 */
    @Test
    fun aPartialTransferOffersItsCounterpartAndAnExpenseIsItsOwn() = test {
        val open = started()
        val first = open.record(1)
        open.run()
        val rule = (open.rules.state.value as RulesState.Ready).rules.single { it.rule.id == SyntheticReplay.fromSavings.id }
        open.rules.save(SyntheticReplay.fromSavings, rule.revision)
        val partial = open.record(clone(first, 90_000))
        val payment = open.record(
            clone(SyntheticReplay.line(14), 0, body = "Платеж на 3 450 ₽, счет RUB\nБаланс 29 000,00 ₽")
                .copy(postTime = first.postTime + 120_000, notificationWhen = first.postTime + 120_000),
        )
        assertEquals(1, open.run().created())
        assertStates(first to DecisionState.DONE, partial to DecisionState.TASK, payment to DecisionState.DONE)
        val offered = open.processing.counterparts(open.proposal(partial))
        assertEquals(
            listOf(open.one(first).id),
            offered.entries.map { (it as TransactionEntry.Readable).stored.transaction.id },
        )
        assertEquals(TransactionType.EXPENSE, open.one(payment).type)
        assertEquals(black, open.one(payment).primary.accountId)
        assertEquals(1, open.of(first).size)
        assertEquals(2, links().size)
    }

    private fun testRule(template: String) = Rule(
        id = Bank.ruleId(9),
        name = "Test",
        institutionId = bank,
        packageName = SyntheticReplay.BANK_APP,
        purpose = Purpose.OPERATION,
        all = listOf(Condition(SyntheticReplay.message, ConditionTest.PRESENT)),
        reads = listOf(Read(SyntheticReplay.message, listOf(Bank.template(template)))),
        values = Values(TransactionType.EXPENSE, account = black),
        currencyTokens = mapOf("₽" to rub),
    )

    /** S18 */
    @Test
    fun aDoubtfulNumberNeverBecomesATransaction() = test {
        class Case(val template: String, val body: String, val big: String, val amount: String?)

        val cases = listOf(
            Case("{booked} at {merchant}", "Pay 12\uFE0F34 ₽ at Cafe", "Pay 12\uFE0F34 ₽ at Cafe", null),
            Case("Pay {booked}", "Pay 12\u200B34 ₽", "Pay 12\u200B34 ₽", null),
            Case("Pay {booked}", "Pay 250 ₽ ✔\uFE0F", "Pay 250 ₽ ✔\uFE0F", "250"),
            Case("Pay {booked}", "Pay RUB 10", "Pay RUB 100", null),
            Case("Pay {booked}", "Pay RUB 100", "Pay RUB 10", null),
            Case("Pay {booked}", "Pay RUB 100", "Pay RUB 100.00", "100"),
        )
        for (case in cases) {
            fresh()
            val open = stocked(rules = listOf(testRule(case.template)))
            open.switch(on())
            val event = event(case.body).let { it.copy(text = it.text.copy(bigText = case.big)) }
            open.record(event)
            open.run()
            val preview = open.evaluated(event.id)
            assertEquals(case.body, case.amount == null, preview.openPoints.isNotEmpty())
            if (case.amount == null) {
                assertEquals(case.body, DecisionState.TASK, state(event))
                assertTrue(open.all().isEmpty())
            } else {
                val amount = open.one(event).primary.money.amount!!
                assertEquals(case.body, 0, amount.compareTo(BigDecimal(case.amount)))
            }
        }
    }

    /** S19 */
    @Test
    fun whatChangedAfterTheEvaluationKeepsItFromBeingWritten() = test {
        val changes: List<Pair<suspend (Open) -> Unit, Committed>> = listOf(
            Pair({ open: Open ->
                val rule = (open.rules.state.value as RulesState.Ready).rules
                    .single { it.rule.id == SyntheticReplay.goldPurchase.id }
                open.rules.setEnabled(rule.rule.id, rule.revision, false)
                Unit
            }, Committed.EvaluateAgain),
            Pair({ open: Open ->
                open.finance.update { it.unlinkPackage(wallet, SyntheticReplay.WALLET_APP) }
            }, Committed.Waits),
            Pair({ open: Open ->
                open.finance.update { it.setAccountArchived(gold, true) }
            }, Committed.EvaluateAgain),
            Pair({ open: Open -> open.switch(ProcessingSettings()) }, Committed.Waits),
        )
        for ((change, expected) in changes) {
            fresh()
            val open = started()
            val event = open.record(22)
            open.walk()
            val inputs = open.inputs()
            val evaluation = open.evaluated(event.id, inputs)
            change(open)
            assertEquals(expected, open.processing.commit(event.id, evaluation, inputs))
            assertEquals(0, open.run().created())
            assertTrue(open.all().isEmpty())
        }
    }

    /** S21 A */
    @Test
    fun aManualSaveBeforeTheWorkerLeavesItNothingToDo() = test {
        val open = started()
        val event = open.record(14)
        open.walk()
        val inputs = open.inputs()
        val evaluation = open.evaluated(event.id, inputs)
        open.save(checkNotNull(evaluation.proposal), event)
        assertEquals(Committed.Handled, open.processing.commit(event.id, evaluation, inputs))
        assertEquals(Decision.OWNER, open.decision(event).result)
        assertEquals(1, open.all().size)
    }

    /** S21 B */
    @Test
    fun aManualSaveAfterTheWorkerIsAskedAbout() = test {
        val open = started()
        val event = open.record(14)
        val proposal = open.proposal(event)
        assertEquals(1, open.run().created())
        val refused = runCatching { open.save(proposal, event) }.exceptionOrNull()
        assertTrue(refused is EventTakenException)
        assertEquals(setOf(open.one(event).id.value), (refused as EventTakenException).links)
        assertEquals(1, open.all().size)
    }

    /** S22 */
    @Test
    fun ignoringUnlinkingAndDeletingBringNothingBack() = test {
        val undo: List<suspend (Open, CapturedEvent) -> Unit> = listOf(
            { open, event ->
                open.transactions.review(open.one(event).id, 1, skobkin.bankrobber.finance.transactions.SaveAs.IGNORED)
            },
            { open, event -> open.transactions.unlink(open.one(event).id, event.id) },
            { open, event -> open.transactions.delete(open.one(event).id, 1) },
        )
        for (change in undo) {
            fresh()
            var open = started()
            val event = open.record(22)
            assertEquals(1, open.run().created())
            change(open, event)
            val left = open.all()
            open = restart(open)
            open.processing.processPending()
            assertEquals(emptyList<Committed>(), open.run())
            assertEquals(Committed.Handled, open.commit(event.id))
            assertEquals(left, open.all())
        }
    }

    private val secondBank = InstitutionId("10000000-0000-0000-0000-00000000000b")
    private val secondAccount = AccountId("30000000-0000-0000-0000-00000000000b")

    /** Demo Wallet and Demo Second on one app, each with its own words. */
    private suspend fun shared(settings: ProcessingSettings): Open {
        val catalog = SyntheticReplay.catalog
            .addInstitution(secondBank, "Demo Second", null)
            .linkPackage(secondBank, SyntheticReplay.WALLET_APP)
        val withAccount = catalog.copy(
            accounts = catalog.accounts + (secondAccount to Account(secondAccount, secondBank, "Second", kzt)),
        )
        val second = SyntheticReplay.goldPurchase.copy(
            id = Bank.ruleId(8),
            institutionId = secondBank,
            values = Values(TransactionType.EXPENSE, account = secondAccount),
        )
        val open = stocked(withAccount, SyntheticReplay.profile + second)
        open.switch(settings)
        return open
    }

    /** S25 */
    @Test
    fun aConflictIsNotSettledByTheBankThatIsOff() = test {
        val open = shared(on(listOf(wallet)))
        val event = open.record(22)
        assertEquals(0, open.run().created())
        assertEquals(DecisionState.TASK, state(event))
        assertTrue("TWO_INSTITUTIONS" in open.decision(event).reasons)
        assertTrue(open.all().isEmpty())
    }

    /** S25 */
    @Test
    fun theOnlyMatchingBankDecidesWhetherItIsPrepared() = test {
        for (enabled in listOf(true, false)) {
            fresh()
            val open = shared(on(listOf(if (enabled) wallet else bank)))
            val rule = (open.rules.state.value as RulesState.Ready).rules.single { it.rule.id == Bank.ruleId(8) }
            open.rules.delete(rule.rule.id, rule.revision)
            // Demo Second stays on, so that the event is recorded while some bank of the app is.
            open.switch(on(listOf(if (enabled) wallet else secondBank)))
            val event = open.record(22)
            assertEquals(if (enabled) 1 else 0, open.run().created())
            if (!enabled) {
                assertEquals(DecisionState.DONE, state(event))
                assertEquals(listOf(Decision.BANK_OFF), open.decision(event).reasons)
            }
        }
    }

    /** S26 */
    @Test
    fun equalWithdrawalsAndFeesStayFourTransactions() = test {
        val rules = listOf("Cash {booked}" to 11, "Fee {booked}" to 12).map { (template, number) ->
            testRule(template).copy(
                id = Bank.ruleId(number),
                all = listOf(Condition(SyntheticReplay.message, ConditionTest.STARTS_WITH, listOf(template.take(3)))),
            )
        }
        var open = stocked(rules = rules)
        open.switch(on())
        open.record(event("Cash 4 100 ₽", time = 10_000))
        open.record(event("Fee 85 ₽", time = 11_000))
        assertEquals(2, open.run().created())
        open = restart(open)
        open.record(event("Cash 4 100 ₽", time = 20_000))
        open.record(event("Fee 85 ₽", time = 21_000))
        assertEquals(2, open.run().created())
        assertEquals(4, open.all().size)
        assertTrue(open.all().all { it.review == Review.NEEDS_REVIEW && it.primary.accountId == black })
        assertEquals(4, links().size)
        for (transaction in open.all()) {
            assertTrue((open.transactions.find(transaction.id) as TransactionLookup.Found).relations.isEmpty())
        }
        assertNull(open.all().firstOrNull { it.primary.accountId == savings })
    }

    /** After a transaction was made separately, what is left of the item has to know it. */
    @Test
    fun anUpdateDecidedByItsOwnTransactionIsToldToTheOnesStillOpen() = test {
        val open = started()
        val first = open.record(22)
        open.run()
        fun update(offset: Long) = clone(first, offset, key = first.key, keepWhen = true)
        val second = open.record(update(40_000))
        val third = open.record(update(80_000))
        open.run()
        assertStates(first to DecisionState.DONE, second to DecisionState.TASK, third to DecisionState.TASK)
        val before = open.processing.decision(second.id) as DecisionLookup.Found

        open.save(open.proposal(third), third)

        assertStates(first to DecisionState.DONE, second to DecisionState.TASK, third to DecisionState.DONE)
        val after = open.processing.decision(second.id) as DecisionLookup.Found
        assertTrue(third.id in after.decision.related)
        assertTrue(after.revision > before.revision)
        val alerts = open.processing.item(second.id).alerts
        assertEquals(listOf(first.id, second.id, third.id), alerts.map { it.eventId })
        assertEquals(1, alerts.last().links.size)
    }
}
