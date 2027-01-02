package skobkin.bankrobber.storage

import android.database.Cursor
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.finance.rules.Condition
import skobkin.bankrobber.finance.rules.ConditionTest
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Read
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.SyntheticReplay
import skobkin.bankrobber.finance.rules.Values
import skobkin.bankrobber.finance.rules.black
import skobkin.bankrobber.finance.rules.rub
import skobkin.bankrobber.finance.transactions.PartialMoney
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Side
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingSettings

/**
 * Failures, restarts and races: the acceptance scenarios about them by their IDs, the review table, each
 * check of a commit, and the actions of the owner.
 */
@RunWith(AndroidJUnit4::class)
internal class ProcessingRecoveryTest : ProcessingTestBase() {
    private val bank = SyntheticReplay.bank
    private val wallet = SyntheticReplay.wallet
    private val app = SyntheticReplay.BANK_APP

    /** Line 22 walked and evaluated, ready to be committed. */
    private class Ready(val open: ProcessingTestBase.Open, val event: CapturedEvent, val inputs: EvaluationInputs, val evaluation: Evaluation) {
        suspend fun commit() = open.processing.commit(event.id, evaluation, inputs)
    }

    private suspend fun evaluatedOf(open: Open, event: CapturedEvent): Ready {
        open.walk()
        val inputs = open.inputs()
        return Ready(open, event, inputs, open.evaluated(event.id, inputs))
    }

    private suspend fun ready(line: Int = 22): Ready {
        val open = started()
        return evaluatedOf(open, open.record(line))
    }

    private suspend fun assertOneCreation(open: Open, event: CapturedEvent) {
        assertEquals(1, open.all().size)
        assertEquals(listOf(event.id), links())
        assertStates(event to DecisionState.DONE)
        assertEquals(open.one(event).id.value, open.decision(event).transactionId)
    }

    // The checks of a commit, in their order

    /** Check 1 */
    @Test
    fun anUnreadableDecisionBlocksAndIsShownUnderTheProblems() = test {
        val ready = ready()
        sql("UPDATE event_decisions SET payload = x'0102'")
        assertEquals(Committed.Blocked, ready.commit())
        assertTrue(ready.open.all().isEmpty())
        assertEquals(mapOf(DecisionState.PROBLEM to 1), ready.open.ready.counts)
        val page = ready.open.processing.page(DecisionState.PROBLEM)
        assertEquals(listOf(DecisionEntry(ready.event.id, DecisionLookup.Unreadable)), page.entries)
    }

    /** Check 2 */
    @Test
    fun aDecidedEventIsNeverWrittenAgain() = test {
        val ready = ready()
        ready.open.processing.leaveWaiting(setOf(ready.event.id))
        assertEquals(Committed.Handled, ready.commit())
        assertTrue(ready.open.all().isEmpty())
        assertEquals(listOf(Decision.LEFT_FOR_MANUAL_USE), ready.open.decision(ready.event).reasons)
    }

    /** Check 3, S23 A */
    @Test
    fun anEventDeletedBeforeTheWriteIsDropped() = test {
        val ready = ready()
        ready.open.events.delete(ready.event.id)
        assertEquals(Committed.Dropped, ready.commit())
        assertTrue(ready.open.all().isEmpty())
        assertTrue(rows().isEmpty())
        assertEquals(emptyMap<DecisionState, Int>(), ready.open.ready.counts)
    }

    /** Check 3 */
    @Test
    fun whileTheEventHistoryIsUnavailableTheRowWaits() = test {
        val ready = ready()
        ready.open.events.down = true
        assertEquals(Committed.Unavailable, ready.commit())
        assertStates(ready.event to DecisionState.WAITING)
        assertEquals(0, ready.open.decision(ready.event).attempts)
        ready.open.events.down = false
        assertTrue(ready.commit() is Committed.Created)
    }

    /** Check 4: every link counts, also one that leads to nothing. */
    @Test
    fun anyLinkOfTheEventMakesItTheOwners() = test {
        val ready = ready()
        sql("PRAGMA foreign_keys = OFF")
        sql("INSERT INTO transaction_events VALUES (?, ?)", TransactionId.random().value, ready.event.id)
        assertEquals(Committed.TakenByOwner, ready.commit())
        assertStates(ready.event to DecisionState.DONE)
        assertEquals(Decision.OWNER, ready.open.decision(ready.event).result)
        assertTrue(ready.open.all().isEmpty())
    }

    /** Check 5: nothing is concluded while the row is not free to go. */
    @Test
    fun whileNoEligibleBankIsOnTheRowOnlyWaits() = test {
        val ready = ready()
        ready.open.switch(on().copy(paused = true))
        val nothing = Evaluation(Outcome.UNMATCHED)
        assertEquals(Committed.Waits, ready.open.processing.commit(ready.event.id, nothing, ready.inputs))
        assertStates(ready.event to DecisionState.WAITING)
        assertEquals(emptyList<String>(), ready.open.processing.next())
    }

    /** Check 6 */
    @Test
    fun anAccountRenamedSinceTheEvaluationIsEvaluatedAgain() = test {
        val ready = ready()
        ready.open.finance.update {
            it.copy(accounts = it.accounts.mapValues { (_, account) -> account.copy(name = "${account.name}!") })
        }
        assertEquals(Committed.EvaluateAgain, ready.commit())
        assertStates(ready.event to DecisionState.WAITING)
        assertEquals(1, ready.open.run().created())
    }

    /** Check 7 */
    @Test
    fun anExcludedEventIsDoneWithItsRule() = test {
        val open = started()
        val event = open.record(16)
        assertEquals(listOf<Committed>(Committed.Decided(DecisionState.DONE)), open.run())
        assertEquals("EXCLUDED", open.decision(event).result)
        assertEquals(listOf(SyntheticReplay.promotions.id.value), open.decision(event).rules)
    }

    /** Check 8 */
    @Test
    fun anEvaluationThatFailedIsAProblemNamingItsReason() = test {
        val ready = ready()
        val failed = Evaluation(Outcome.ERROR, error = skobkin.bankrobber.finance.rules.ErrorReason.TOO_MUCH_WORK)
        assertEquals(
            Committed.Decided(DecisionState.PROBLEM),
            ready.open.processing.commit(ready.event.id, failed, ready.inputs),
        )
        assertEquals(listOf("TOO_MUCH_WORK"), ready.open.decision(ready.event).reasons)
    }

    /** Check 9 */
    @Test
    fun anUnrecognizedEventIsKeptApart() = test {
        val open = started()
        val event = open.record(event())
        assertEquals(listOf<Committed>(Committed.Decided(DecisionState.UNMATCHED)), open.run())
        assertEquals("UNMATCHED", open.decision(event).result)
    }

    private val second = skobkin.bankrobber.finance.InstitutionId("10000000-0000-0000-0000-00000000000b")
    private val secondAccount = AccountId("30000000-0000-0000-0000-00000000000b")

    private fun sharedRule(number: Int, institution: skobkin.bankrobber.finance.InstitutionId, account: AccountId, word: String) = Rule(
        id = Bank.ruleId(number),
        name = "Rule $number",
        institutionId = institution,
        packageName = app,
        purpose = Purpose.OPERATION,
        all = listOf(Condition(SyntheticReplay.message, ConditionTest.STARTS_WITH, listOf(word))),
        reads = listOf(Read(SyntheticReplay.message, listOf(Bank.template("$word {booked}")))),
        values = Values(TransactionType.EXPENSE, account = account),
        currencyTokens = mapOf("₽" to rub),
    )

    /** Demo Bank, and Demo Second on the same app; "First" and "Second" tell their alerts apart. */
    private suspend fun shared(): Open {
        val linked = SyntheticReplay.catalog.addInstitution(second, "Demo Second", null).linkPackage(second, app)
        val catalog = linked.copy(
            accounts = linked.accounts + (secondAccount to Account(secondAccount, second, "Second", rub)),
        )
        return stocked(
            catalog,
            listOf(sharedRule(21, bank, black, "First"), sharedRule(22, second, secondAccount, "Second")),
        )
    }

    /** Check 10a; the review table's shared app, also with the button. */
    @Test
    fun aBankSwitchedOnAfterTheRecordingNeverGetsTheEvent() = test {
        val open = shared()
        open.switch(on(listOf(bank)))
        val event = open.record(event("Second 10 ₽"))
        open.walk()
        open.switch(on(listOf(bank, second)))
        assertEquals(0, open.run().created())
        open.processing.processPending()
        assertEquals(0, open.run().created())
        assertStates(event to DecisionState.DONE)
        assertEquals(listOf(Decision.BANK_OFF), open.decision(event).reasons)

        fresh()
        val early = shared()
        early.switch(on(listOf(bank, second)))
        early.record(event("Second 10 ₽"))
        assertEquals(1, early.run().created())
    }

    /** Check 10b */
    @Test
    fun anEventOfABankThatWasBeingSwitchedOnIsUncertain() = test {
        val open = shared()
        open.switch(on(listOf(bank)))
        var event: CapturedEvent? = null
        open.events.afterPosition = {
            if (event == null) event = open.record(event("Second 10 ₽"))
        }
        open.switch(on(listOf(bank, second)))
        open.events.afterPosition = {}
        assertEquals(listOf<Committed>(Committed.Decided(DecisionState.UNCERTAIN)), open.run())
        assertStates(event!! to DecisionState.UNCERTAIN)
        assertTrue(open.all().isEmpty())
        assertEquals(null, open.decision(event!!).result)
    }

    /** Check 10c; the review table's shared app with the bank off and on again. */
    @Test
    fun aMatchedBankThatWasOffSinceWaitsForTheButton() = test {
        val open = shared()
        open.switch(on(listOf(bank, second)))
        val theirs = open.record(event("Second 10 ₽"))
        open.walk()
        open.switch(on(listOf(bank)))
        open.switch(on(listOf(bank, second)))
        val ours = open.record(event("First 20 ₽"))
        assertEquals(1, open.run().created())
        assertStates(theirs to DecisionState.WAITING, ours to DecisionState.DONE)
        assertEquals(setOf(second), open.decision(theirs).waitsFor)
        assertEquals("no further evaluation", emptyList<String>(), open.processing.next())
        open.switch(on(listOf(bank, second)))
        assertEquals(emptyList<String>(), open.processing.next())

        // Variant: off again after the button, before the commit.
        open.processing.processPending()
        assertEquals(listOf(theirs.id), open.processing.next())
        val inputs = open.inputs()
        val evaluation = open.evaluated(theirs.id, inputs)
        open.switch(on(listOf(bank)))
        assertEquals(Committed.Waits, open.processing.commit(theirs.id, evaluation, inputs))
        assertEquals(1, open.all().size)

        open.switch(on(listOf(bank, second)))
        open.processing.processPending()
        assertEquals(1, open.run().created())
        assertEquals(2, open.all().size)
    }

    /** Check 10c: a change of the rules offers the row once more. */
    @Test
    fun aRowThatWaitsForItsBankIsOfferedAgainAfterAChangeOfTheRules() = test {
        val open = shared()
        open.switch(on(listOf(bank, second)))
        val theirs = open.record(event("Second 10 ₽"))
        open.walk()
        open.switch(on(listOf(bank)))
        open.switch(on(listOf(bank, second)))
        open.run()
        assertEquals(emptyList<String>(), open.processing.next())
        open.rules.save(sharedRule(23, bank, black, "Third"), null)
        assertEquals(listOf(theirs.id), open.processing.next())
    }

    /** Check 11: without it the update would be a second transaction. */
    @Test
    fun anUpdateAsksInsteadOfCreating() = test {
        val open = started()
        val first = open.record(22)
        val update = open.record(clone(first, 1_000, key = first.key, keepWhen = true))
        assertEquals(1, open.run().created())
        assertStates(first to DecisionState.DONE, update to DecisionState.TASK)
    }

    /** Check 11: the later post waits while the earlier one is still to be decided. */
    @Test
    fun anUpdateWaitsForTheEarlierPost() = test {
        val open = started()
        val first = open.record(22)
        val update = open.record(clone(first, 1_000, key = first.key, keepWhen = true))
        open.walk()
        assertEquals(listOf(first.id), open.processing.next())
        assertEquals(Committed.Waits, open.commit(update.id))
        assertStates(first to DecisionState.WAITING, update to DecisionState.WAITING)
    }

    /** Check 11: an earlier post whose decision is gone may have been about money. */
    @Test
    fun anUpdateOfAPostWhoseDecisionIsGoneAsks() = test {
        val open = started()
        val first = open.record(clone(SyntheticReplay.line(22), 0, body = "Processing"))
        val update = open.record(clone(SyntheticReplay.line(22), 0, key = first.key))
        open.walk()
        sql("DELETE FROM event_decisions WHERE event_id = ?", first.id)
        assertEquals(Committed.Decided(DecisionState.TASK), open.commit(update.id))
    }

    // The owner acts on a later post than the one that would be created

    private fun update(of: CapturedEvent, offset: Long = 1_000) =
        clone(of, offset, key = of.key, keepWhen = true)

    private suspend fun Open.assertAsksAbout(earlier: CapturedEvent, done: CapturedEvent) {
        assertStates(earlier to DecisionState.TASK, done to DecisionState.DONE)
        assertEquals(listOf(done.id), decision(earlier).related)
        assertEquals(listOf(Decision.POSSIBLE_UPDATE), decision(earlier).reasons)
        val alerts = processing.item(earlier.id).alerts
        assertEquals(listOf(earlier.id, done.id), alerts.map { it.eventId })
        assertEquals(1, alerts.last().links.size)
        assertEquals(1, all().size)
    }

    /** Check 11, the other way round: the owner saves or links the later of two waiting posts. */
    @Test
    fun theOwnersLaterPostMakesTheEarlierOneAsk() = test {
        val actions: List<suspend (Open, CapturedEvent) -> Unit> = listOf(
            { open, event -> open.save(open.proposal(event), event) },
            { open, event ->
                val saved = open.save(open.proposal(event))
                open.transactions.link(saved.transaction.id, event.id)
            },
            { open, event ->
                val saved = open.save(open.proposal(event))
                open.processing.linkEvidence(setOf(event.id), saved.transaction.id, saved.revision)
            },
        )
        for (act in actions) {
            fresh()
            val open = started()
            val first = open.record(22)
            val later = open.record(update(first))
            open.walk()
            act(open, later)
            open.run()
            open.assertAsksAbout(first, later)
        }
    }

    @Test
    fun aLaterPostSavedBeforeTheWalkReachedItMakesTheEarlierOneAsk() = test {
        for (walkedFirst in listOf(false, true)) {
            fresh()
            val open = started()
            val first = open.record(22)
            if (walkedFirst) open.walk()
            val later = open.record(update(first))
            open.save(open.proposal(later), later)
            open.run()
            open.assertAsksAbout(first, later)
        }
    }

    @Test
    fun createSeparatelyOnAnUpdateMakesTheEarlierPostThatWaitsAsk() = test {
        val open = started()
        val first = open.record(22)
        open.walk()
        open.switch(on().copy(paused = true))
        open.switch(on())
        val later = open.record(update(first))
        open.run()
        assertStates(first to DecisionState.WAITING, later to DecisionState.TASK)
        open.save(open.proposal(later), later)
        open.processing.processPending()
        assertEquals(0, open.run().created())
        open.assertAsksAbout(first, later)
    }

    @Test
    fun anEarlierPostThatIsAProblemIsPartOfTheItemAndAsks() = test {
        val open = started()
        sql("UPDATE rules SET payload = x'0102' WHERE id = ?", SyntheticReplay.services.id.value)
        open.finance.retry()
        val first = open.record(22)
        open.run()
        assertStates(first to DecisionState.PROBLEM)
        open.rules.deleteUnreadable((open.rules.state.value as RulesState.Ready).unreadable.single().row)
        open.rules.save(SyntheticReplay.services, null)
        val later = open.record(update(first))
        open.run()
        assertStates(first to DecisionState.PROBLEM, later to DecisionState.TASK)
        assertEquals(listOf(first.id, later.id), open.processing.item(later.id).alerts.map { it.eventId })
        val saved = open.save(open.proposal(later))
        for (refused in listOf(
            runCatching { open.processing.dismiss(setOf(later.id)) },
            runCatching { open.processing.linkEvidence(setOf(later.id), saved.transaction.id, saved.revision) },
        )) {
            assertTrue("${refused.exceptionOrNull()}", refused.exceptionOrNull() is ItemChangedException)
        }
        open.transactions.link(saved.transaction.id, later.id)
        open.processing.processPending()
        assertEquals(0, open.run().created())
        open.assertAsksAbout(first, later)
    }

    /** Check 12 */
    @Test
    fun anUnclearEventIsAnItemNotADraft() = test {
        val open = started()
        val event = open.record(clone(SyntheticReplay.line(22), 0, body = "Покупка: 1 200,00 ₸, комиссия 30 ₸\nDEMO TEL\nДоступно: 86 700,00 ₸"))
        assertEquals(listOf<Committed>(Committed.Decided(DecisionState.TASK)), open.run())
        assertEquals("REVIEW", open.decision(event).result)
        assertTrue("ADDITIONAL_AMOUNT" in open.decision(event).reasons)
        assertTrue(open.all().isEmpty())
    }

    /** Check 13; the review table's counterpart race. */
    @Test
    fun aTransferSavedByHandBetweenEvaluationAndCommitIsFound() = test {
        val ready = ready(1)
        ready.open.save(checkNotNull(ready.evaluation.proposal))
        assertEquals(Committed.Decided(DecisionState.TASK), ready.commit())
        assertEquals(1, ready.open.all().size)
        assertTrue(links().isEmpty())
    }

    /** Check 14 */
    @Test
    fun aCleanEventBecomesOneTransactionForReview() = test {
        val ready = ready()
        val created = ready.commit() as Committed.Created
        val transaction = ready.open.one(ready.event)
        assertEquals(created.transactionId, transaction.id)
        assertTrue("not the evaluator's ID", transaction.id != ready.evaluation.proposal!!.id)
        assertEquals(Review.NEEDS_REVIEW, transaction.review)
        assertEquals(ready.evaluation.proposal!!.occurrence, transaction.occurrence)
        assertEquals("COMPLETE", ready.open.decision(ready.event).result)
        assertOneCreation(ready.open, ready.event)
    }

    /** Check 14 */
    @Test
    fun aRefusedSelectionIsAnItem() = test {
        val ready = ready()
        val proposal = ready.evaluation.proposal!!
        val gone = proposal.copy(primary = proposal.primary.copy(accountId = AccountId("30000000-0000-0000-0000-0000000000ff")))
        val result = ready.open.processing.commit(ready.event.id, ready.evaluation.copy(proposal = gone), ready.inputs)
        assertEquals(Committed.Decided(DecisionState.TASK), result)
        assertEquals(listOf(Decision.REFUSED), ready.open.decision(ready.event).reasons)
        assertTrue(ready.open.all().isEmpty())
    }

    // Failures and restarts

    /** S08 A and B */
    @Test
    fun aKillBeforeSchedulingOrBeforeTheWriteStillGivesOneTransaction() = test {
        var open = started()
        val appended = open.record(22)
        open = restart(open)
        assertEquals(1, open.run().created())
        assertOneCreation(open, appended)

        fresh()
        val ready = ready()
        val restarted = restart(ready.open)
        coroutineScope { List(2) { async(Dispatchers.Default) { restarted.run() } }.awaitAll() }
        assertOneCreation(restarted, ready.event)
        assertEquals(emptyList<Committed>(), restart(restarted).run())
    }

    /** S08, two workers. */
    @Test
    fun twoCommitsOfOneEventCreateOneTransaction() = test {
        val ready = ready()
        val results = coroutineScope { List(2) { async(Dispatchers.Default) { ready.commit() } }.awaitAll() }
        assertEquals(1, results.count { it is Committed.Created })
        assertEquals(1, results.count { it == Committed.Handled })
        assertOneCreation(ready.open, ready.event)
    }

    /** S09 */
    @Test
    fun aWriteThatFailsInsideLeavesNothingAndIsMadeAgain() = test {
        for (table in listOf("transaction_events" to "INSERT", "event_decisions" to "UPDATE")) {
            fresh()
            val ready = ready(14)
            sql("CREATE TRIGGER fails BEFORE ${table.second} ON ${table.first} " +
                "WHEN ${if (table.second == "INSERT") "1" else "NEW.state = 'DONE'"} BEGIN SELECT RAISE(ABORT, 'fails'); END")
            assertEquals(Committed.Failed, ready.commit())
            assertTrue(ready.open.all().isEmpty())
            assertTrue(links().isEmpty())
            assertStates(ready.event to DecisionState.WAITING)
            assertEquals(1, ready.open.decision(ready.event).attempts)
            sql("DROP TRIGGER fails")
            assertEquals(1, ready.open.run().created())
            assertOneCreation(ready.open, ready.event)
        }
    }

    /** S09 */
    @Test
    fun aKillOrAFailureAfterTheCommitKeepsTheSameTransaction() = test {
        val failing = ready(14)
        faults[commits + 1] = Fault.FAILS_AFTERWARDS
        val created = failing.commit() as Committed.Created
        assertEquals(created.transactionId, failing.open.one(failing.event).id)
        assertEquals(Committed.Handled, failing.commit())
        assertOneCreation(failing.open, failing.event)

        fresh()
        val killed = ready(14)
        faults[commits + 1] = Fault.DIES_AFTERWARDS
        assertTrue(runCatching { killed.commit() }.exceptionOrNull() is Killed)
        val open = restart(killed.open)
        assertEquals(emptyList<Committed>(), open.run())
        assertOneCreation(open, killed.event)
    }

    @Test
    fun afterFiveFailedWritesTheEventIsAProblemUntilTheButton() = test {
        val ready = ready()
        repeat(5) {
            faults[commits + 1] = Fault.FAILS_INSTEAD
            assertEquals(Committed.Failed, ready.commit())
        }
        assertStates(ready.event to DecisionState.PROBLEM)
        assertEquals(listOf(Decision.TEMPORARY), ready.open.decision(ready.event).reasons)
        assertEquals(emptyList<Committed>(), ready.open.run())
        ready.open.processing.processPending()
        assertEquals(0, ready.open.decision(ready.event).attempts)
        assertEquals(1, ready.open.run().created())
    }

    /** S20 */
    @Test
    fun aKeyOutageAndAFailedWriteOnlyDelay() = test {
        val open = started()
        val events = listOf(14, 22, 27).map { open.record(it) }
        open.walk()
        val inputs = open.inputs()
        val evaluations = events.map { open.evaluated(it.id, inputs) }
        keys.failing = 100
        open.finance.retry()
        for ((index, event) in events.withIndex()) {
            assertEquals(Committed.Unavailable, open.processing.commit(event.id, evaluations[index], inputs))
        }
        assertTrue(links().isEmpty())
        keys.failing = 0
        open.finance.retry()
        assertEquals("an outage is no attempt", 0, open.decision(events[0]).attempts)
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertEquals(3, open.run().created())
        assertEquals(3, links().size)
    }

    /** S20 */
    @Test
    fun anUnreadableExclusionBlocksItsBankOnlyUntilItIsRepaired() = test {
        val open = started()
        sql("UPDATE rules SET payload = x'0102' WHERE id = ?", SyntheticReplay.services.id.value)
        open.finance.retry()
        val events = listOf(14, 22, 27).map { open.record(it) }
        assertEquals(1, open.run().created())
        assertStates(
            events[0] to DecisionState.DONE,
            events[1] to DecisionState.PROBLEM,
            events[2] to DecisionState.PROBLEM,
        )
        assertEquals(listOf("UNREADABLE_RULE"), open.decision(events[1]).reasons)
        val row = (open.rules.state.value as RulesState.Ready).unreadable.single().row
        open.rules.deleteUnreadable(row)
        open.rules.save(SyntheticReplay.services, null)
        open.processing.processPending()
        assertEquals(2, open.run().created())
        assertEquals(3, links().size)
    }

    /** S23 B */
    @Test
    fun anEventDeletedAfterTheWriteLeavesItsTransaction() = test {
        val ready = ready()
        ready.commit()
        ready.open.events.delete(ready.event.id)
        assertTrue(ready.open.processing.sweep())
        assertEquals(1, ready.open.all().size)
        assertEquals(listOf(ready.event.id), links())
        assertStates(ready.event to DecisionState.DONE)
    }

    /** S23 C */
    @Test
    fun aClearedHistoryAndAClockSetBackStillPrepareTheNewPurchase() = test {
        val open = started()
        open.record(22)
        assertEquals(1, open.run().created())
        open.events.deleteAll()
        val later = open.record(clone(SyntheticReplay.line(27), -1_000_000_000))
        assertEquals(1, open.run().created())
        assertEquals(2, open.all().size)
        assertEquals(1, open.of(later).size)
    }

    /** The review table's lost key memory. */
    @Test
    fun theSameNotificationAfterAClearedHistoryIsAskedAbout() = test {
        val open = started()
        val first = open.record(22)
        open.run()
        open.events.deleteAll()
        val again = open.record(clone(first, 0, key = first.key))
        assertEquals(0, open.run().created())
        assertEquals(DecisionState.TASK, state(again))
    }

    /** S24 */
    @Test
    fun aFinanceResetLeavesNothingThatPreparesOrSuppresses() = test {
        var open = started()
        listOf(1, 22).forEach { open.record(it) }
        assertEquals(2, open.run().created())
        open.finance.reset()
        assertEquals(ProcessingState.Ready(), open.processing.state.value)
        open = restart(open)
        open.finance.update { SyntheticReplay.catalog }
        SyntheticReplay.profile.forEach { open.rules.save(it, null) }
        open.switch(on())
        assertEquals(emptyList<Committed>(), open.run())
        assertTrue(rows().isEmpty())
        assertTrue(open.events.find(SyntheticReplay.line(1).id) is EventLookup.Found)
        open.record(clone(SyntheticReplay.line(22), 60_000))
        assertEquals(1, open.run().created())
    }

    private fun damageEvent(id: String): () -> Unit {
        val (seq, payload) = database(eventFile) { db ->
            db.rawQuery("SELECT seq, payload FROM events WHERE uuid = ?", arrayOf(id)).use {
                check(it.moveToFirst())
                it.getLong(0) to it.getBlob(1)
            }
        }
        database(eventFile) { it.execSQL("UPDATE events SET payload = x'0102' WHERE seq = $seq") }
        return { database(eventFile) { it.execSQL("UPDATE events SET payload = ? WHERE seq = $seq", arrayOf(payload)) } }
    }

    /** S27 */
    @Test
    fun anUnreadableEventDoesNotHoldUpTheLaterOneAndIsPreparedAfterItsRepair() = test {
        val open = started()
        val first = open.record(14)
        val gap = open.record(22)
        val last = open.record(27)
        val repair = damageEvent(gap.id)
        assertEquals(2, open.run().created())
        assertStates(first to DecisionState.DONE, gap to DecisionState.PROBLEM, last to DecisionState.DONE)
        repair()
        assertTrue(open.processing.retryUnreadable())
        assertEquals(1, open.run().created())
        assertEquals(3, open.all().size)
        assertEquals(3, links().size)
        assertEquals(mapOf(DecisionState.DONE to 3), open.ready.counts)
    }

    /** S27, when an update of the unreadable event was read meanwhile. */
    @Test
    fun aRepairedEventWithAnUpdateNeverBecomesASecondTransaction() = test {
        for (case in listOf("created", "waiting", "removed since")) {
            fresh()
            val open = started()
            val gap = open.record(22)
            val repair = damageEvent(gap.id)
            val update = open.record(clone(gap, 1_000, key = gap.key, keepWhen = true))
            if (case == "removed since") open.record(clone(gap, 2_000, key = gap.key).copy(type = EventType.REMOVED))
            if (case == "waiting") open.walk() else open.run()
            repair()
            assertTrue(open.processing.retryUnreadable())
            // Of the two only one waits for the other.
            if (case == "waiting") assertEquals(listOf(update.id), open.processing.next())
            open.run()
            assertEquals(case, 1, open.all().size)
            assertEquals(case, DecisionState.DONE, state(update))
            assertEquals(case, DecisionState.TASK, state(gap))
        }
    }

    /** S27, with another notification of the key that says nothing about it. */
    @Test
    fun aRepairedEventWhoseKeyTellsNothingIsPrepared() = test {
        val later = started()
        val gap = later.record(22)
        val repair = damageEvent(gap.id)
        later.record(clone(gap, 1_000, key = gap.key, keepWhen = true, body = "Processing"))
        later.run()
        repair()
        assertTrue(later.processing.retryUnreadable())
        assertEquals(1, later.run().created())

        fresh()
        val closed = started()
        val before = closed.record(22)
        closed.record(clone(before, 1_000, key = before.key).copy(type = EventType.REMOVED))
        val reused = closed.record(clone(before, 2_000, key = before.key, keepWhen = true))
        val mend = damageEvent(reused.id)
        closed.run()
        mend()
        assertTrue(closed.processing.retryUnreadable())
        assertEquals(1, closed.run().created())
        assertEquals(2, closed.all().size)
    }

    /** The review table's Off during an outage, in a running process. */
    @Test
    fun offDuringAnOutagePreparesTheKnownBacklogByTheButtonOnly() = test {
        val open = started()
        repeat(3) { open.record(clone(SyntheticReplay.line(22), it * 60_000L)) }
        open.events.down = true
        open.switch(ProcessingSettings())
        open.events.down = false
        // The switch is completed once the history can be read again.
        assertTrue(open.processing.completeSwitch())
        val off = open.record(clone(SyntheticReplay.line(22), 600_000))
        assertEquals(emptyList<Committed>(), open.run())
        assertEquals(3, rows().values.count { it == DecisionState.WAITING })
        open.switch(on())
        assertEquals(emptyList<Committed>(), open.run())
        open.processing.processPending()
        assertEquals(3, open.run().created())
        assertTrue(off.id !in rows())
    }

    /** The review table's crash while switching on. */
    @Test
    fun aCrashWhileSwitchingOnCreatesOnlyFromWhatFollows() = test {
        var open = stocked()
        faults[commits + 2] = Fault.FAILS_INSTEAD
        open.switch(on())
        val between = List(2) { open.record(clone(SyntheticReplay.line(22), it * 60_000L)) }
        open = restart(open)
        open.run()
        val next = open.record(clone(SyntheticReplay.line(22), 600_000))
        assertEquals(1, open.run().created())
        assertStates(
            between[0] to DecisionState.UNCERTAIN,
            between[1] to DecisionState.UNCERTAIN,
            next to DecisionState.DONE,
        )
    }

    /** The review table's damaged settings. */
    @Test
    fun afterAResetTheUndecidedOnesAreNeverPreparedByThemselves() = test {
        var open = started()
        val walked = open.record(22)
        open.run()
        val unread = List(2) { open.record(clone(SyntheticReplay.line(22), (it + 1) * 60_000L)) }
        val manual = open.record(clone(SyntheticReplay.line(22), 600_000))
        open.save(open.proposal(manual), manual)
        sql("UPDATE processing SET payload = x'0102'")
        open = restart(open)
        open.processing.resetToOff()
        open = restart(open)
        open.switch(on())
        open.processing.processPending()
        assertEquals(emptyList<Committed>(), open.run())
        assertStates(
            walked to DecisionState.DONE,
            unread[0] to DecisionState.UNCERTAIN,
            unread[1] to DecisionState.UNCERTAIN,
            manual to DecisionState.DONE,
        )
        assertEquals(2, open.all().size)
    }

    /** The review table's UNCERTAIN, and its way out. */
    @Test
    fun uncertainEventsAreLeftToTheOwner() = test {
        val open = stocked()
        faults[commits + 2] = Fault.FAILS_INSTEAD
        open.switch(on())
        val unclear = open.record(22)
        val removal = open.record(25)
        open.run()
        assertStates(unclear to DecisionState.UNCERTAIN, removal to DecisionState.DONE)
        open.processing.leaveAllUncertain()
        assertStates(unclear to DecisionState.DONE, removal to DecisionState.DONE)
        assertEquals(mapOf(DecisionState.DONE to 2), open.ready.counts)
    }

    /** The review table's everything Off and on again, and a read that fails once. */
    @Test
    fun whatFollowsAnOffAndOnIsPreparedAlsoAfterAFailedRead() = test {
        val open = started()
        open.switch(ProcessingSettings())
        open.record(14)
        open.run()
        open.switch(on())
        open.record(22)
        open.events.down = true
        assertEquals(emptyList<Committed>(), open.run())
        open.events.down = false
        assertEquals(1, open.run().created())
    }

    // Updates

    private fun updates(first: CapturedEvent) =
        (1..3).map { clone(first, it * 1_000L, key = first.key, keepWhen = true) }

    /** The review table's several updates. */
    @Test
    fun severalUpdatesAreOneItemThatIsLinkedAsAWhole() = test {
        val open = started()
        val first = open.record(22)
        val later = updates(first).map { open.record(it) }
        assertEquals(1, open.run().created())
        val item = open.processing.item(later[1].id)
        assertEquals(listOf(first.id) + later.map { it.id }, item.alerts.map { it.eventId })
        val fourth = open.record(clone(first, 4_000, key = first.key, keepWhen = true))
        open.walk()
        val target = open.one(first)
        val shown = later.map { it.id }.toSet()
        val refused = runCatching { open.processing.linkEvidence(shown, target.id, 1) }.exceptionOrNull()
        assertTrue("$refused", refused is ItemChangedException)
        assertTrue(runCatching { open.processing.dismiss(shown) }.exceptionOrNull() is ItemChangedException)
        assertEquals(1, links().size)
        open.run()
        open.processing.linkEvidence(shown + fourth.id, target.id, 1)
        assertEquals(5, links().size)
        assertEquals(mapOf(DecisionState.DONE to 5), open.ready.counts)
    }

    // An item is acted on as it was shown

    /** All that an action of the owner could write. */
    private fun written(): List<String> = database { db ->
        listOf("event_decisions", "transactions", "transaction_events").flatMap { table ->
            db.rawQuery("SELECT * FROM $table ORDER BY 1, 2", null).use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        add(
                            (0 until rows.columnCount).joinToString("|", "$table|") {
                                when (rows.getType(it)) {
                                    Cursor.FIELD_TYPE_BLOB -> rows.getBlob(it).contentToString()
                                    else -> "${rows.getString(it)}"
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    private suspend fun Open.assertRefused(shown: Set<String>, target: TransactionId, asItem: Boolean = true) {
        val before = written()
        for (action in listOf<suspend () -> Unit>(
            { processing.linkEvidence(shown, target, 1, asItem) },
            { processing.dismiss(shown, asItem) },
        )) {
            val refused = runCatching { action() }.exceptionOrNull()
            assertTrue("$refused", refused is ItemChangedException)
            assertEquals(before, written())
        }
    }

    @Test
    fun aShownItemThatLostAnAlertMeanwhileIsRefused() = test {
        val resolutions: List<Pair<String, suspend (Open, CapturedEvent, TransactionId) -> Unit>> = listOf(
            "saved" to { open, event, _ -> open.save(open.proposal(event), event) },
            "linked" to { open, event, target -> open.transactions.link(target, event.id) },
        )
        for ((name, resolve) in resolutions) {
            fresh()
            val open = started()
            val first = open.record(22)
            val (a, b) = updates(first).take(2).map { open.record(it) }
            open.run()
            val target = open.one(first).id
            resolve(open, a, target)
            assertEquals(name, listOf(DecisionState.DONE, DecisionState.TASK), listOf(state(a), state(b)))
            open.assertRefused(setOf(a.id, b.id), target)
        }
    }

    /** The list of problems dismisses one alert of an item by itself. */
    @Test
    fun aShownItemWhoseProblemWasDismissedMeanwhileIsRefused() = test {
        val open = started()
        sql("UPDATE rules SET payload = x'0102' WHERE id = ?", SyntheticReplay.services.id.value)
        open.finance.retry()
        val first = open.record(22)
        open.run()
        open.rules.deleteUnreadable((open.rules.state.value as RulesState.Ready).unreadable.single().row)
        open.rules.save(SyntheticReplay.services, null)
        val later = open.record(update(first))
        open.run()
        assertStates(first to DecisionState.PROBLEM, later to DecisionState.TASK)
        val target = open.save(open.proposal(later)).transaction.id

        open.processing.dismiss(setOf(first.id))

        assertStates(first to DecisionState.DONE, later to DecisionState.TASK)
        open.assertRefused(setOf(first.id, later.id), target)
    }

    @Test
    fun aShownItemWithNothingLeftOpenIsRefusedButTakesEvidenceOnPurpose() = test {
        val open = started()
        val first = open.record(22)
        val later = updates(first).take(2).map { open.record(it) }
        open.run()
        val target = open.one(first).id
        later.forEach { open.save(open.proposal(it), it) }
        val shown = later.map { it.id }.toSet()

        open.assertRefused(shown, target)

        open.processing.linkEvidence(shown, target, 1)
        assertEquals(5, links().size)
    }

    @Test
    fun aShownItemIsRefusedWithoutATaskAndActedOnWhileItIsAsShown() = test {
        for (dismissed in listOf(false, true)) {
            fresh()
            val open = started()
            val first = open.record(22)
            val later = updates(first).take(2).map { open.record(it) }
            open.run()
            val target = open.one(first).id
            val third = open.record(updates(first)[2])
            open.walk()
            val shown = later.map { it.id }.toSet()
            open.assertRefused(shown, target, asItem = false)
            open.assertRefused(shown, target)
            open.run()
            // A settled one is not an item, though it shares the post.
            open.assertRefused(setOf(first.id), target)

            val all = shown + third.id
            if (dismissed) {
                open.processing.dismiss(all, asItem = true)
            } else {
                open.processing.linkEvidence(all, target, 1, asItem = true)
            }

            assertEquals(mapOf(DecisionState.DONE to 4), open.ready.counts)
            assertEquals(if (dismissed) 1 else 4, links().size)
        }
    }

    @Test
    fun anUncertainOneSettledMeanwhileIsRefused() = test {
        val open = stocked()
        faults[commits + 2] = Fault.FAILS_INSTEAD
        open.switch(on())
        val events = List(2) { open.record(clone(SyntheticReplay.line(22), it * 60_000L)) }
        open.walk()
        assertStates(events[0] to DecisionState.UNCERTAIN, events[1] to DecisionState.UNCERTAIN)
        val target = open.save(open.proposal(events[0])).transaction.id

        open.processing.dismiss(setOf(events[1].id), asItem = true)
        open.transactions.link(target, events[0].id)

        for (event in events) open.assertRefused(setOf(event.id), target)
    }

    /** What no review screen does: the owner adds a notification to a transaction on purpose. */
    @Test
    fun evidenceOnPurposeIsTakenFromANotificationThatIsNoItem() = test {
        val open = started()
        val done = open.record(22)
        open.run()
        val target = open.one(done).id
        val other = open.save(open.proposal(done)).transaction.id
        val waiting = List(2) { open.record(clone(SyntheticReplay.line(22), (it + 1) * 3_600_000L)) }
        open.walk()
        val unwalked = List(2) { open.record(clone(SyntheticReplay.line(22), (it + 3) * 3_600_000L)) }
        assertStates(done to DecisionState.DONE, waiting[0] to DecisionState.WAITING, waiting[1] to DecisionState.WAITING)

        open.transactions.link(other, done.id)
        open.transactions.link(other, waiting[0].id)
        open.transactions.link(other, unwalked[0].id)
        open.processing.linkEvidence(setOf(waiting[1].id), target, 1)
        open.processing.linkEvidence(setOf(unwalked[1].id), target, 1)

        assertEquals(6, links().size)
    }

    @Test
    fun aTargetThatChangedOrIsGoneIsRefused() = test {
        val open = started()
        val first = open.record(22)
        val update = open.record(updates(first).first())
        open.run()
        val target = open.one(first)
        for ((id, revision) in listOf(target.id to 2L, TransactionId.random() to 1L)) {
            val refused = runCatching { open.processing.linkEvidence(setOf(update.id), id, revision) }
            assertTrue(refused.exceptionOrNull() is TargetChangedException)
        }
        assertEquals(1, links().size)
        assertEquals(DecisionState.TASK, state(update))
    }

    /** The review table's update with another shop. */
    @Test
    fun onlyTheNotificationItselfMakesAnUpdate() = test {
        val open = started()
        val first = open.record(22)
        val other = "Покупка: 3 800 AMD (5 032,15 ₸)\nOTHER SHOP\nДоступно: 1,00 ₸"
        open.record(clone(first, 1_000, key = first.key, keepWhen = true, body = other))
        assertEquals(1, open.run().created())
        assertEquals(1, rows().values.count { it == DecisionState.TASK })

        fresh()
        val reused = started()
        val base = SyntheticReplay.line(22).copy(notificationWhen = 0)
        reused.record(base)
        reused.record(clone(base, 1_000, key = base.key, keepWhen = true))
        assertEquals(2, reused.run().created())

        fresh()
        val processing = started()
        val waiting = processing.record(clone(SyntheticReplay.line(22), 0, key = "k", body = "Processing"))
        processing.record(clone(SyntheticReplay.line(22), 0, key = "k"))
        assertEquals(1, processing.run().created())
        assertEquals(DecisionState.UNMATCHED, state(waiting))
        assertEquals(0, rows().values.count { it == DecisionState.TASK })
    }

    /** The review table's counterpart race, for an update whose earlier post the owner linked meanwhile. */
    @Test
    fun anEarlierPostLinkedByHandStillMakesAnUpdate() = test {
        val open = started()
        val first = open.record(clone(SyntheticReplay.line(22), 0, body = "Processing"))
        val later = open.record(clone(SyntheticReplay.line(22), 0, key = first.key))
        open.walk()
        val inputs = open.inputs()
        val evaluation = open.evaluated(later.id, inputs)
        open.save(checkNotNull(evaluation.proposal), first)
        assertEquals(Committed.Decided(DecisionState.TASK), open.processing.commit(later.id, evaluation, inputs))
        assertEquals(1, open.all().size)
    }

    /** The review table's pushed-out key. */
    @Test
    fun aPostUnderAPushedOutKeyIsAskedAbout() = test {
        val open = started()
        fun purchase(key: String, time: Long, posted: Long) =
            clone(SyntheticReplay.line(22), 0, key = key).copy(notificationWhen = time, postTime = posted)
        open.record(purchase("pushed", 100, 200))
        repeat(200) { open.record(event(key = "filler-$it", time = 0)) }
        open.walk()
        val whenMatches = open.record(purchase("a", 100, 250))
        val postTimeMatches = open.record(purchase("b", 150, 200))
        val newer = open.record(purchase("c", 150, 250))
        open.walk()
        assertEquals(Committed.Decided(DecisionState.TASK), open.commit(whenMatches.id))
        assertEquals(Committed.Decided(DecisionState.TASK), open.commit(postTimeMatches.id))
        assertTrue(open.commit(newer.id) is Committed.Created)
    }

    // Counterparts

    private suspend fun Open.entry(change: (Transaction) -> Transaction) {
        val proposal = proposal(SyntheticReplay.line(1).also { events.append(it) })
        save(change(proposal))
    }

    @Test
    fun whatCountsAsAPossibleCounterpart() = test {
        class Case(val name: String, val expected: DecisionState, val prepare: suspend (Open) -> Unit)

        val original = SyntheticReplay.line(1)
        suspend fun Open.manual(change: (Transaction) -> Transaction = { it }): StoredTransaction {
            val event = event().let { original.copy(id = it.id, key = it.key) }
            events.append(event)
            return save(change(proposal(event)))
        }
        fun Transaction.later(by: Long) = copy(occurrence = occurrence!!.copy(at = occurrence!!.at + by))
        val cases = listOf(
            Case("ten minutes later", DecisionState.TASK) { it.manual { t -> t.later(600_000) } },
            Case("over ten minutes", DecisionState.DONE) { it.manual { t -> t.later(600_001) } },
            Case("undated", DecisionState.DONE) { it.manual { t -> t.copy(occurrence = null) } },
            Case("ignored", DecisionState.TASK) {
                val saved = it.manual()
                it.transactions.review(saved.transaction.id, saved.revision, SaveAs.IGNORED)
            },
            Case("unreadable", DecisionState.TASK) {
                it.manual()
                sql("UPDATE transactions SET payload = x'0102'")
            },
            Case("fifty other amounts", DecisionState.DONE) { open ->
                repeat(50) { _ -> open.manual { t -> t.otherAmount() } }
            },
            Case("fifty-one rows", DecisionState.TASK) { open ->
                repeat(51) { _ -> open.manual { t -> t.otherAmount() } }
            },
        )
        for (case in cases) {
            fresh()
            val open = stocked()
            case.prepare(open)
            open.switch(on())
            val event = open.record(clone(original, 0))
            open.run()
            assertEquals(case.name, case.expected, state(event))
        }
    }

    /** A save of line 1's proposal as [change] has it, linked to no notification. */
    private suspend fun Open.drafts(count: Int = 1, change: (Transaction) -> Transaction) {
        val proposal = proposal(record(1))
        repeat(count) { save(change(proposal)) }
    }

    private fun Transaction.from(account: AccountId?) = copy(primary = primary.copy(accountId = account, cardId = null))

    private fun Transaction.to(account: AccountId?) =
        copy(destination = destination.copy(accountId = account, cardId = null))

    private fun Transaction.untyped() = copy(type = null, destination = Side.EMPTY)

    @Test
    fun aDraftThatSharesNoAccountDoesNotHoldUpACompleteTransfer() = test {
        class Case(val name: String, val count: Int, val change: (Transaction) -> Transaction)

        val cases = listOf(
            Case("untyped", 1) { it.from(null).untyped() },
            Case("transfer", 1) { it.from(null).to(null) },
            Case("sixty untyped", 60) { it.from(null).untyped() },
            Case("sixty transfers", 60) { it.from(null).to(null) },
        )
        for (case in cases) {
            fresh()
            val open = stocked()
            open.drafts(case.count, case.change)
            open.switch(on())
            val event = open.record(clone(SyntheticReplay.line(1), 0))
            assertEquals(case.name, 1, open.run().created())
            assertEquals(case.name, DecisionState.DONE, state(event))
        }
    }

    @Test
    fun aDraftThatSharesOneAccountIsAPossibleCounterpart() = test {
        val cases = listOf<Pair<String, (Transaction) -> Transaction>>(
            "untyped, paying side" to { it.untyped() },
            "paying side" to { it.to(null) },
            "receiving side" to { it.from(null) },
            "account on one side, amount on the other" to {
                val money = it.primary.money.copy(amount = java.math.BigDecimal.ONE)
                it.to(null).copy(primary = it.primary.copy(money = money))
            },
        )
        for ((name, change) in cases) {
            fresh()
            val open = stocked()
            open.drafts(change = change)
            open.switch(on())
            val event = open.record(clone(SyntheticReplay.line(1), 0))
            assertEquals(name, 0, open.run().created())
            assertEquals(name, listOf(Decision.POSSIBLE_COUNTERPART), open.decision(event).reasons)
        }
    }

    @Test
    fun ofTwoDraftsWithOneAccountEachNoneIsChosen() = test {
        val open = stocked()
        open.drafts { it.to(null) }
        open.drafts { it.from(null) }
        open.switch(on())
        val event = open.record(clone(SyntheticReplay.line(1), 0))
        assertEquals(0, open.run().created())
        assertEquals(DecisionState.TASK, state(event))
        assertEquals(2, open.processing.counterparts(open.proposal(event)).entries.size)
        assertTrue(links().isEmpty())
    }

    @Test
    fun anUnreadableRowCountsOnlyWithASharedAccount() = test {
        val cases = listOf<Triple<String, DecisionState, (Transaction) -> Transaction>>(
            Triple("one account", DecisionState.TASK) { it.to(null) },
            Triple("no account", DecisionState.DONE) { it.from(null).to(null) },
        )
        for ((name, expected, change) in cases) {
            fresh()
            val open = stocked()
            open.drafts(change = change)
            sql("UPDATE transactions SET payload = x'0102'")
            open.switch(on())
            val event = open.record(clone(SyntheticReplay.line(1), 0))
            open.run()
            assertEquals(name, expected, state(event))
        }
    }

    private fun Transaction.otherAmount(): Transaction {
        val money = PartialMoney(java.math.BigDecimal.ONE, primary.money.currencyId)
        return copy(primary = primary.copy(money = money), destination = destination.copy(money = money))
    }

    // Deleting against the commit

    /** Both orders of a deletion and a commit. */
    @Test
    fun aDeletionWinsWhenItIsFirst() = test {
        val ready = ready()
        ready.open.events.delete(ready.event.id)
        assertEquals(Committed.Dropped, ready.commit())
        fresh()
        val after = ready()
        assertTrue(after.commit() is Committed.Created)
        after.open.events.delete(after.event.id)
        assertEquals(1, after.open.all().size)
        assertEquals(Committed.Handled, after.commit())
    }

    @Test
    fun anItemAsksTheEventHistoryWithoutTheLockOfTheStore() = test {
        val open = started()
        val first = open.record(22)
        open.record(update(first))
        open.run()
        val free = mutableListOf<Boolean>()
        coroutineScope {
            open.events.beforeFind = {
                val other = async(Dispatchers.Default) { open.processing.decision(first.id) }
                free += withTimeoutOrNull(2_000) { other.await() } != null
            }
            assertEquals(2, open.processing.item(first.id).alerts.size)
        }
        assertEquals(listOf(true, true), free)
    }

    // Each action of the owner is one commit

    private fun decisionRows(): List<String> = database { db ->
        val query = "SELECT event_id, state, revision, hex(payload) FROM event_decisions ORDER BY event_id"
        db.rawQuery(query, null).use {
            buildList { while (it.moveToNext()) add("${it.getString(0)} ${it.getString(1)} ${it.getString(2)} ${it.getString(3)}") }
        }
    }

    private fun failDecisionWrites(of: String? = null) {
        val only = of?.let { "WHEN NEW.event_id = '$it' " }.orEmpty()
        for (write in listOf("INSERT", "UPDATE")) {
            sql("CREATE TRIGGER fails_$write BEFORE $write ON event_decisions ${only}BEGIN SELECT RAISE(ABORT, 'fails'); END")
        }
    }

    /** [action] fails as a whole: no transaction, no link and no row changes. */
    private suspend fun Open.assertLeavesNothing(of: String? = null, action: suspend () -> Unit) {
        val transactions = all()
        val linked = links()
        val rows = decisionRows()
        failDecisionWrites(of)
        assertTrue(runCatching { action() }.isFailure)
        assertEquals(transactions, all())
        assertEquals(linked, links())
        assertEquals(rows, decisionRows())
        for (write in listOf("INSERT", "UPDATE")) sql("DROP TRIGGER fails_$write")
    }

    @Test
    fun aSaveOrALinkThatCannotMarkTheEventWritesNothing() = test {
        val open = started()
        val walked = open.record(22)
        open.walk()
        val unwalked = open.record(27)
        for (event in listOf(walked, unwalked)) {
            val proposal = open.proposal(event)
            open.assertLeavesNothing { open.save(proposal, event) }
            val saved = open.save(proposal)
            open.assertLeavesNothing { open.transactions.link(saved.transaction.id, event.id) }
        }
    }

    @Test
    fun aMergeThatCannotMarkItsEventsWritesNothing() = test {
        val open = stocked()
        val (request, _) = open.mergeable()
        open.switch(on())
        open.assertLeavesNothing { open.transactions.merge(request) }
    }

    @Test
    fun evidenceForThreeAlertsThatCannotBeMarkedLinksNone() = test {
        val open = started()
        val first = open.record(22)
        val later = (1..3).map { open.record(update(first, it * 1_000L)) }
        open.run()
        val target = open.one(first)
        open.assertLeavesNothing {
            open.processing.linkEvidence(later.map { it.id }.toSet(), target.id, 1)
        }
        assertEquals(1, links().size)
    }

    @Test
    fun aSaveThatCannotTellTheEarlierPostWritesNothing() = test {
        val open = started()
        val first = open.record(22)
        val later = open.record(update(first))
        open.walk()
        val proposal = open.proposal(later)
        open.assertLeavesNothing(of = first.id) { open.save(proposal, later) }
        open.save(proposal, later)
        assertEquals(listOf(later.id), open.decision(first).related)
    }

    /** The commit arrived although it failed: the counts are not read from the database that was given up. */
    @Test
    fun anUncertainSaveLeavesTheStateReadable() = test {
        val open = started()
        val event = open.record(22)
        val proposal = open.proposal(event)
        faults[commits + 1] = Fault.FAILS_AFTERWARDS
        open.save(proposal, event)
        assertEquals(mapOf(DecisionState.DONE to 1), open.ready.counts)
    }

    @Test
    fun aRowWhoseBankLostTheAppIsUncertainWhileOneThatMayHaveBeenOnStillHasIt() = test {
        val open = shared()
        open.switch(on(listOf(bank)))
        var event: CapturedEvent? = null
        open.events.afterPosition = {
            if (event == null) event = open.record(event("Second 10 ₽"))
        }
        open.switch(on(listOf(bank, second)))
        open.events.afterPosition = {}
        // Recorded while Demo Bank was on and Demo Second was being switched on.
        open.walk()
        assertStates(event!! to DecisionState.WAITING)
        open.finance.update { it.unlinkPackage(bank, app) }
        open.processing.processPending()
        assertStates(event!! to DecisionState.UNCERTAIN)
    }

    @Test
    fun leavingAllUncertainOnesChangesTheirStateOnly() = test {
        val open = stocked()
        faults[commits + 2] = Fault.FAILS_INSTEAD
        open.switch(on())
        val events = List(2) { open.record(clone(SyntheticReplay.line(22), it * 60_000L)) }
        open.walk()
        sql("UPDATE event_decisions SET payload = x'0102' WHERE event_id = ?", events[1].id)
        val before = decisionRows()
        open.processing.leaveAllUncertain()
        assertEquals(before.map { it.replace(" UNCERTAIN 1 ", " DONE 2 ") }, decisionRows())
        assertEquals(mapOf(DecisionState.DONE to 2), open.ready.counts)
        assertEquals(null, open.decision(events[0]).result)
    }

    @Test
    fun rowsThatAreNotOfferedAreNotReadAgainUntilSomethingChanges() = test {
        val open = started()
        val events = List(3) { open.record(event()) }
        open.walk()
        open.switch(on().copy(paused = true))
        assertEquals(emptyList<String>(), open.processing.next())
        // Read again, these would be found to be damaged.
        sql("UPDATE event_decisions SET payload = x'0102'")
        assertEquals(emptyList<String>(), open.processing.next())
        assertEquals(mapOf(DecisionState.WAITING to 3), rows().values.groupingBy { it }.eachCount())
        sql("UPDATE event_decisions SET revision = revision + 1 WHERE event_id = ?", events[0].id)
        open.processing.next()
        assertEquals(DecisionState.PROBLEM, state(events[0]))
        assertEquals(DecisionState.WAITING, state(events[1]))
        open.switch(on())
        open.processing.next()
        assertEquals(mapOf(DecisionState.PROBLEM to 3), rows().values.groupingBy { it }.eachCount())
    }

    @Test
    fun theSearchForACounterpartReadsTheDaysAroundItOnly() = test {
        val open = stocked()
        val proposal = open.proposal(open.record(1))
        val (query, arguments) = checkNotNull(open.transactions.counterpartQuery(proposal))
        val plan = database { db ->
            db.rawQuery("EXPLAIN QUERY PLAN $query", arguments).use {
                buildList { while (it.moveToNext()) add(it.getString(3)) }
            }
        }
        assertTrue("$plan", plan.any { "transactions_day" in it })
    }

    // The owner's actions

    @Test
    fun aManualLinkOrSaveDecidesAlsoBeforeTheWalk() = test {
        val open = stocked()
        val old = open.record(14)
        val manual = open.save(open.proposal(old))
        open.switch(on())
        val saved = open.record(22)
        val linked = open.record(27)
        open.save(open.proposal(saved), saved)
        open.transactions.link(manual.transaction.id, linked.id)
        assertStates(saved to DecisionState.DONE, linked to DecisionState.DONE)
        assertEquals(mapOf(DecisionState.DONE to 2), open.ready.counts)
        assertEquals(Decision.OWNER, open.decision(linked).result)
        open.transactions.unlink(manual.transaction.id, linked.id)
        assertEquals(emptyList<Committed>(), open.run())
        assertEquals(2, open.all().size)
    }

    @Test
    fun withoutOptInAManualSaveWritesNothingToTheNewTables() = test {
        val open = stocked()
        val event = open.record(22)
        val saved = open.save(open.proposal(event), event)
        val other = open.record(27)
        open.transactions.link(saved.transaction.id, other.id)
        assertTrue(rows().isEmpty())
        assertEquals(emptyList<String>(), notes())
    }

    // Linked by hand without the walk having recorded them

    /** The three ways in which the owner links a notification. */
    private enum class Link { SAVE, LINK, EVIDENCE }

    private suspend fun Open.byHand(how: Link, event: CapturedEvent, proposal: Transaction? = null) {
        val values = proposal ?: proposal(event)
        when (how) {
            Link.SAVE -> save(values, event)
            Link.LINK -> transactions.link(save(values).transaction.id, event.id)
            Link.EVIDENCE -> {
                val saved = save(values)
                processing.linkEvidence(setOf(event.id), saved.transaction.id, saved.revision)
            }
        }
    }

    private fun paused() = on().copy(paused = true)

    /** [later] is asked about as an update of [earlier], and nothing was created besides the owner's own. */
    private suspend fun Open.assertOnlyAsked(later: CapturedEvent, earlier: CapturedEvent) {
        assertEquals(0, run().created())
        assertEquals(DecisionState.TASK, state(later))
        assertEquals(Decision.POSSIBLE_UPDATE, decision(later).reasons.first())
        assertEquals(listOf(earlier.id), decision(later).related)
        assertEquals(1, all().size)
        assertEquals(emptyList<String>(), notes())
    }

    @Test
    fun whatWasLinkedByHandWhilePausedOrOffIsKnownToItsLaterUpdate() = test {
        for (how in Link.entries) {
            for (stopped in listOf(paused(), ProcessingSettings())) {
                for (walked in listOf(false, true)) {
                    fresh()
                    val open = started()
                    open.switch(stopped)
                    val first = open.record(22)
                    open.byHand(how, first)
                    if (walked) assertEquals(0, open.run().created())
                    open.switch(on())
                    val later = open.record(update(first))
                    open.assertOnlyAsked(later, first)
                }
            }
        }
    }

    @Test
    fun whatWasLinkedByHandWhilePausedIsKnownAfterRestartsBetweenAllSteps() = test {
        var open = started()
        open.switch(paused())
        open = restart(open)
        val first = open.record(22)
        open = restart(open)
        open.byHand(Link.SAVE, first)
        open = restart(open)
        open.switch(on())
        open = restart(open)
        val later = open.record(update(first))
        open = restart(open)
        open.assertOnlyAsked(later, first)
    }

    @Test
    fun whatWasRecordedWhilePausedAndSavedOnlyAfterwardsIsKnownToItsUpdate() = test {
        for (walked in listOf(false, true)) {
            fresh()
            val open = started()
            open.switch(paused())
            val first = open.record(22)
            open.switch(on())
            val later = if (walked) open.record(update(first)).also { open.walk() } else null
            open.byHand(Link.SAVE, first)
            open.assertOnlyAsked(later ?: open.record(update(first)), first)
        }
    }

    /** The walk records it as the last one of a span, which is forgotten with that. */
    @Test
    fun whatWasSavedByHandRightBeforeAPauseIsNamedOnceByItsUpdate() = test {
        val open = started()
        val first = open.record(22)
        open.byHand(Link.SAVE, first)
        open.switch(paused())
        open.run()
        open.switch(on())
        open.assertOnlyAsked(open.record(update(first)), first)
    }

    /** An earlier post waits, and its update is saved by hand while paused. */
    @Test
    fun anUpdateSavedByHandWhilePausedKeepsTheEarlierPostFromBeingPrepared() = test {
        for (how in Link.entries) {
            for (walked in listOf(true, false)) {
                for (restarted in listOf(false, true)) {
                    fresh()
                    var open = started()
                    val first = open.record(22)
                    if (walked) open.walk()
                    open.switch(paused())
                    val later = open.record(update(first))
                    open.byHand(how, later)
                    if (restarted) open = restart(open)
                    open.switch(on())
                    open.processing.processPending()
                    assertEquals(0, open.run().created())
                    assertStates(first to DecisionState.TASK, later to DecisionState.DONE)
                    assertEquals(listOf(later.id), open.decision(first).related)
                    assertEquals(1, open.all().size)
                }
            }
        }
    }

    @Test
    fun anUpdateSavedByHandAfterTheEvaluationKeepsTheEarlierPostFromBeingCreated() = test {
        val ready = ready()
        val later = ready.open.record(update(ready.event))
        ready.open.byHand(Link.SAVE, later)
        assertEquals(Committed.Waits, ready.commit())
        assertEquals(0, ready.open.run().created())
        assertEquals(DecisionState.TASK, state(ready.event))
        assertEquals(1, ready.open.all().size)
    }

    /** Saves a notification of a pause by hand, resumes, and returns what [next] then records. */
    private suspend fun savedInAPause(next: suspend Open.(CapturedEvent) -> CapturedEvent) {
        fresh()
        val open = started()
        open.switch(paused())
        val first = open.record(22)
        open.byHand(Link.SAVE, first)
        open.run()
        open.switch(on())
        val later = open.next(first)
        assertEquals(1, open.run().created())
        assertEquals(DecisionState.DONE, state(later))
        assertEquals(2, open.all().size)
    }

    private suspend fun Open.removalOf(event: CapturedEvent) =
        record(clone(event, 500, key = event.key).copy(type = EventType.REMOVED))

    // Removals, and rows that the open keys do not tell of

    /** As direction 2 above, with the removal walked before the owner saves. */
    @Test
    fun anUpdateSavedByHandAfterTheRemovalKeepsTheEarlierPostFromBeingPrepared() = test {
        val open = started()
        val first = open.record(22)
        open.walk()
        open.switch(paused())
        val later = open.record(update(first))
        open.switch(on())
        open.removalOf(later)
        open.walk()
        open.byHand(Link.SAVE, later)
        open.processing.processPending()
        assertEquals(0, open.run().created())
        assertEquals(DecisionState.TASK, state(first))
        assertEquals(listOf(later.id), open.decision(first).related)
        assertEquals(1, open.all().size)
    }

    @Test
    fun whatWasSavedByHandAfterItsUpdateAndRemovalWereWalkedStillHasTheUpdateAsked() = test {
        val open = started()
        open.switch(paused())
        val first = open.record(22)
        open.switch(on())
        val later = open.record(update(first))
        open.removalOf(later)
        open.walk()
        open.byHand(Link.SAVE, first)
        open.assertOnlyAsked(later, first)
    }

    @Test
    fun aSaveBetweenTheLookAtTheNotesAndTheBatchIsStillTold() = test {
        val open = started()
        open.switch(paused())
        val first = open.record(22)
        open.switch(on())
        val later = open.record(update(first))
        open.removalOf(later)
        val proposal = open.proposal(first)
        var saved = false
        open.events.beforeRead = {
            if (!saved) {
                saved = true
                open.byHand(Link.SAVE, first, proposal)
            }
        }
        open.walk()
        assertTrue(saved)
        open.assertOnlyAsked(later, first)
    }

    @Test
    fun anUpdateOfADamagedRowSavedByHandKeepsTheEarlierPostFromBeingPrepared() = test {
        val open = started()
        val first = open.record(22)
        val later = open.record(update(first))
        open.walk()
        open.switch(paused())
        sql("UPDATE event_decisions SET payload = x'0102' WHERE event_id = ?", later.id)
        open.byHand(Link.SAVE, later)
        open.switch(on())
        open.processing.processPending()
        assertEquals(0, open.run().created())
        assertEquals(DecisionState.TASK, state(first))
        assertEquals(listOf(later.id), open.decision(first).related)
        assertEquals(1, open.all().size)
    }

    @Test
    fun aRemovalBetweenTheEarlierPostAndTheOneSavedByHandKeepsThemApart() = test {
        for (recordedWhileOn in listOf(true, false)) {
            fresh()
            val open = started()
            val first = open.record(22)
            open.walk()
            if (recordedWhileOn) {
                open.removalOf(first)
                open.walk()
                open.switch(paused())
            } else {
                open.switch(paused())
                open.removalOf(first)
            }
            val later = open.record(update(first))
            open.byHand(Link.SAVE, later)
            open.switch(on())
            open.walk()
            open.processing.processPending()
            assertEquals(1, open.run().created())
            assertEquals(DecisionState.DONE, state(first))
            assertEquals(2, open.all().size)
        }
    }

    /** Found by the search after a reset, under an app that was linked only after it: no key, no mark. */
    @Test
    fun whatTheSearchFoundAndWasSavedByHandIsKnownToItsUpdate() = test {
        val open = started()
        val app = SyntheticReplay.line(22).packageName
        val bank = SyntheticReplay.catalog.institutions.values.single { app in it.packages }.id
        open.finance.update { it.unlinkPackage(bank, app) }
        val first = open.record(22)
        sql("UPDATE processing SET payload = x'0102'")
        open.processing.resetToOff()
        open.finance.update { it.linkPackage(bank, app) }
        open.processing.lookForMissed()
        open.walk()
        assertEquals(DecisionState.UNCERTAIN, state(first))
        open.byHand(Link.SAVE, first)
        open.switch(on())
        open.walk()
        val later = open.record(update(first))
        assertEquals(0, open.run().created())
        assertEquals(DecisionState.TASK, state(later))
        assertEquals(1, open.all().size)
    }

    @Test
    fun aRowThatCouldNotBeReadAndWasMarkedAsHandledIsNotedWhenLinked() = test {
        val open = started()
        val first = open.record(22)
        open.walk()
        sql("UPDATE event_decisions SET payload = x'0102'")
        assertEquals(Committed.Blocked, open.commit(first))
        open.processing.markHandled(first.id)
        open.byHand(Link.SAVE, first)
        assertEquals(listOf(first.id), notes())
    }

    private suspend fun Open.commit(event: CapturedEvent) = commit(event.id)

    @Test
    fun whatWasNotedAndLookedAtIsNotNotedAgain() = test {
        val open = stocked()
        val (request, _) = open.mergeable()
        open.switch(on())
        open.switch(paused())
        val first = open.record(22)
        open.byHand(Link.SAVE, first)
        open.run()
        assertEquals(emptyList<String>(), notes())
        open.transactions.link(open.save(open.proposal(first)).transaction.id, first.id)
        assertEquals(emptyList<String>(), notes())
        open.transactions.merge(request)
        open.run()
        assertEquals(emptyList<String>(), notes())
    }

    /** A row from a walk that was behind a search does not prove that the walk recorded its key. */
    @Test
    fun aRowTakenByItsLinkAtTheCommitIsNotedUnlessTheWalkMadeIt() = test {
        val open = started()
        sql("UPDATE processing SET payload = x'0102'")
        open.processing.resetToOff()
        open.switch(on())
        val event = open.record(22)
        open.walk()
        assertEquals(false, open.decision(event).byWalk)
        sql("PRAGMA foreign_keys = OFF")
        sql("INSERT INTO transaction_events VALUES (?, ?)", TransactionId.random().value, event.id)
        assertEquals(Committed.TakenByOwner, open.commit(event))
        assertEquals(listOf(event.id), notes())
    }

    @Test
    fun aNoteWhoseIdCannotBeReadGoesAndBlocksNothing() = test {
        for (zeroed in listOf(false, true)) {
            fresh()
            var open = started()
            open.switch(paused())
            val first = open.record(22)
            open.byHand(Link.SAVE, first)
            if (zeroed) {
                close(open)
                zeroFirstRecordHeader(file, "manual_events")
                open = open().also { it.processing.open() }
            } else {
                sql("UPDATE manual_events SET event_id = x'0102'")
            }
            open.switch(on())
            open.record(clone(first, 1_000))
            assertEquals(1, open.run().created())
            assertEquals(0, noteCount())
        }
    }

    /** The row of the earlier post is made after the open rows were listed: only the keys tell of it. */
    @Test
    fun aRowMadeWhileTheNoteIsComparedIsStillTold() = test {
        val open = started()
        val first = open.record(22)
        val undo = damageEvent(first.id)
        open.walk()
        val other = open.record(event(packageName = first.packageName))
        open.walk()
        open.switch(paused())
        val later = open.record(update(first))
        open.byHand(Link.SAVE, later)
        open.switch(on())
        var repaired = false
        open.events.beforeFind = {
            // The other open row is looked up by the comparison only.
            if (it == other.id && !repaired) {
                repaired = true
                undo()
                assertTrue(open.processing.retryUnreadable())
            }
        }
        open.walk()
        assertTrue(repaired)
        open.processing.processPending()
        assertEquals(0, open.run().created())
        assertStates(first to DecisionState.TASK, other to DecisionState.UNMATCHED, later to DecisionState.DONE)
        assertEquals(listOf(later.id), open.decision(first).related)
        assertEquals(1, open.all().size)
    }

    /** The index still has the ID that the record has lost, so it cannot be deleted by what it reads as. */
    @Test
    fun aNoteWhoseIdWasDamagedIntoAnotherTextGoesAndBlocksNothing() = test {
        var open = started()
        open.switch(paused())
        val first = open.record(22)
        open.byHand(Link.SAVE, first)
        close(open)
        damageFirstText(file, "manual_events")
        open = open().also { it.processing.open() }
        assertTrue(first.id !in notes())
        open.switch(on())
        open.record(clone(first, 1_000))
        assertEquals(1, open.run().created())
        assertEquals(0, noteCount())
    }

    /** The table and its index both have the ID, so either is enough. */
    @Test
    fun aNoteIsKeptWhereOnlyTheTableOrOnlyItsIndexIsDamaged() = test {
        for (page in listOf("manual_events", "sqlite_autoindex_manual_events_1")) {
            fresh()
            var open = started()
            open.switch(paused())
            val first = open.record(22)
            open.byHand(Link.SAVE, first)
            close(open)
            zeroRootPage(file, page)
            open = open().also { it.processing.open() }
            open.switch(on())
            open.assertOnlyAsked(open.record(update(first)), first)
        }
    }

    /** A page of the notes is damaged, which keeps nothing else from working. */
    @Test
    fun aDamagedPageOfTheNotesKeepsNeitherASaveNorTheWalkFromWorking() = test {
        for (page in listOf("manual_events", "sqlite_autoindex_manual_events_1")) {
            for (saves in listOf(true, false)) {
                fresh()
                var open = started()
                open.switch(paused())
                val first = open.record(22)
                close(open)
                zeroRootPage(file, page)
                open = open().also { it.processing.open() }
                if (saves) open.byHand(Link.SAVE, first)
                open.switch(on())
                val later = open.record(if (saves) update(first) else clone(first, 1_000))
                if (saves) {
                    open.assertOnlyAsked(later, first)
                } else {
                    assertEquals(page, 1, open.run().created())
                }
                assertEquals(page, 0, noteCount())
            }
        }
    }

    @Test
    fun whatOnlyResemblesANotificationSavedByHandStaysAutomatic() = test {
        savedInAPause { record(clone(it, 1_000)) }
        savedInAPause { record(clone(it, 1_000, key = it.key)) }
        savedInAPause {
            removalOf(it)
            record(update(it))
        }
    }

    @Test
    fun aKeyUsedAgainAfterARemovalRecordedWhileOnStaysAutomatic() = test {
        val open = started()
        val first = open.record(22)
        open.byHand(Link.SAVE, first)
        open.removalOf(first)
        val later = open.record(update(first))
        assertEquals(1, open.run().created())
        assertEquals(DecisionState.DONE, state(later))
    }

    @Test
    fun nothingElseOfAPauseGetsARowOrATransaction() = test {
        val open = started()
        open.switch(paused())
        val first = open.record(22)
        open.record(27)
        open.byHand(Link.SAVE, first)
        open.run()
        open.switch(on())
        assertEquals(emptyList<Committed>(), open.run())
        assertStates(first to DecisionState.DONE)
        assertEquals(1, open.all().size)
    }

    @Test
    fun nothingIsCreatedUntilWhatWasSavedByHandCouldBeLookedAt() = test {
        val ready = ready()
        ready.open.switch(paused())
        val later = ready.open.record(update(ready.event))
        val proposal = ready.open.proposal(later)
        ready.open.events.findDown = true
        ready.open.byHand(Link.SAVE, later, proposal)
        ready.open.switch(on())
        ready.open.processing.processPending()
        assertEquals(Walk.UNAVAILABLE, ready.open.processing.walk())
        assertEquals(Committed.Waits, ready.commit())
        assertEquals(listOf(later.id), notes())
        assertEquals(1, ready.open.all().size)
        ready.open.events.findDown = false
        assertEquals(0, ready.open.run().created())
        assertEquals(DecisionState.TASK, state(ready.event))
    }

    @Test
    fun whatWasSavedByHandIsLookedAtAlsoAfterAKill() = test {
        for (fault in listOf(Fault.DIES_AFTERWARDS, Fault.FAILS_AFTERWARDS)) {
            fresh()
            var open = started()
            open.switch(paused())
            val first = open.record(22)
            val proposal = open.proposal(first)
            faults[commits + 1] = fault
            runCatching { open.byHand(Link.SAVE, first, proposal) }
            open = restart(open)
            open.switch(on())
            open.assertOnlyAsked(open.record(update(first)), first)
        }
    }

    @Test
    fun aNoteWhoseRemovalWasNotStoredIsKept() = test {
        val open = started()
        open.switch(paused())
        val first = open.record(22)
        open.byHand(Link.SAVE, first)
        faults[commits + 1] = Fault.FAILS_INSTEAD
        assertEquals(Walk.UNAVAILABLE, open.processing.walk())
        assertEquals(listOf(first.id), notes())
        open.switch(on())
        open.assertOnlyAsked(open.record(update(first)), first)
    }

    @Test
    fun aCommitWhileASwitchNotMadeIsOutstandingWaitsAndWritesNothing() = test {
        val open = started()
        val event = open.record(22)
        open.walk()
        val before = open.decision(event)
        sql("ALTER TABLE processing RENAME TO hidden")
        open.finance.update { it.setInstitutionArchived(SyntheticReplay.wallet, true) }
        open.finance.update { it.setInstitutionArchived(SyntheticReplay.wallet, false) }
        sql("ALTER TABLE hidden RENAME TO processing")
        val written = commits

        assertEquals(Committed.Waits, open.commit(event.id))
        assertEquals(written, commits)
        assertEquals(before, open.decision(event))
        assertEquals(DecisionState.WAITING, state(event))
        assertTrue(open.all().isEmpty())
        assertTrue(links().isEmpty())
    }

    @Test
    fun whatWasSavedByHandAndCannotBeReadAnyMoreBlocksNothing() = test {
        for (deleted in listOf(true, false)) {
            fresh()
            val open = started()
            open.switch(paused())
            val first = open.record(22)
            open.byHand(Link.SAVE, first)
            val next = update(first)
            if (deleted) open.events.delete(first.id) else damageEvent(first.id)
            open.switch(on())
            open.record(next)
            assertEquals(1, open.run().created())
            assertEquals(emptyList<String>(), notes())
        }
    }

    /** Two saved halves of one transfer and what merges them. */
    private suspend fun Open.mergeable(): Pair<MergeRequest, List<CapturedEvent>> {
        val expense = record(14)
        val income = record(27)
        val paying = save(proposal(expense), expense)
        val receiving = save(
            proposal(income).copy(type = TransactionType.INCOME, original = PartialMoney.NONE, merchant = null),
            income,
        )
        fun source(stored: StoredTransaction, event: CapturedEvent) =
            MergeSource(stored.transaction.id, stored.revision, setOf(event.id), emptySet())
        val choices = skobkin.bankrobber.finance.transactions.MergeChoices(
            skobkin.bankrobber.finance.transactions.MergeField.entries.associateWith {
                skobkin.bankrobber.finance.transactions.Pick.FIRST
            },
            true,
        )
        val request = MergeRequest(source(paying, expense), source(receiving, income), choices, approve = false)
        return request to listOf(expense, income)
    }

    @Test
    fun aMergeDecidesTheEventsOfBothSides() = test {
        val open = stocked()
        val (request, events) = open.mergeable()
        open.switch(on())
        open.transactions.merge(request)
        assertStates(events[0] to DecisionState.DONE, events[1] to DecisionState.DONE)
    }

    @Test
    fun rowsOfASourceThatIsGoneEndWithTheButton() = test {
        val open = started()
        val bankEvent = open.record(14)
        val walletEvent = open.record(22)
        open.walk()
        open.finance.update { it.unlinkPackage(wallet, SyntheticReplay.WALLET_APP) }
        open.finance.update { it.setInstitutionArchived(bank, true) }
        open.processing.processPending()
        assertStates(bankEvent to DecisionState.DONE, walletEvent to DecisionState.DONE)
        assertEquals(listOf(Decision.SOURCE_REMOVED), open.decision(walletEvent).reasons)
        val before = commits
        open.processing.processPending()
        assertEquals("safe to repeat", before, commits)
    }

    @Test
    fun anUnreadableEventCanBeMarkedAsHandled() = test {
        val open = started()
        val unread = open.record(22)
        damageEvent(unread.id)
        open.walk()
        assertStates(unread to DecisionState.PROBLEM)
        open.processing.markHandled(unread.id)
        assertStates(unread to DecisionState.DONE)
        assertEquals(Decision.HANDLED, open.decision(unread).result)
        assertEquals(mapOf(DecisionState.DONE to 1), open.ready.counts)
        assertTrue(open.processing.retryUnreadable())
        assertStates(unread to DecisionState.DONE)
    }

    @Test
    fun unreadableEventsWithoutAnIdCanBeMarkedAsHandled() = test {
        val open = started()
        val unread = open.record(22)
        damageEvent(unread.id)
        database(eventFile) { it.execSQL("UPDATE events SET uuid = 'row ' || seq") }
        open.walk()
        assertEquals(1, open.ready.unreadableWithoutId)
        open.processing.markHandled(null)
        assertEquals(0, open.ready.unreadableWithoutId)
    }

    @Test
    fun anUnreadableDecisionCanBeMarkedAsHandled() = test {
        val ready = ready()
        sql("UPDATE event_decisions SET payload = x'0102'")
        ready.commit()
        ready.open.processing.markHandled(ready.event.id)
        assertStates(ready.event to DecisionState.DONE)
        assertEquals(Decision.HANDLED, ready.open.decision(ready.event).result)
    }

    @Test
    fun aSweepDropsTheOpenRowsOfDeletedEventsOnly() = test {
        val open = started()
        val events = List(60) { open.record(event(time = it.toLong())) }
        val created = open.record(22)
        open.run()
        val waiting = open.record(14)
        open.walk()
        events.forEach { open.events.delete(it.id) }
        open.events.delete(created.id)
        open.events.delete(waiting.id)
        open.events.down = true
        assertEquals(false, open.processing.sweep())
        assertEquals(62, rows().size)
        open.events.down = false
        assertTrue(open.processing.sweep())
        assertStates(created to DecisionState.DONE)
        assertEquals(mapOf(DecisionState.DONE to 1), open.ready.counts)
    }

    @Test
    fun aClearedHistoryLeavesOnlyTheRowsWithALink() = test {
        val open = started()
        val created = open.record(22)
        open.run()
        val dismissed = open.record(14)
        open.walk()
        open.processing.dismiss(setOf(dismissed.id))
        val handled = List(60) { open.record(event(time = it.toLong())) }
        open.walk()
        open.processing.dismiss(handled.map { it.id }.toSet())

        open.events.delete(handled[0].id)
        assertTrue(open.processing.sweep())
        assertEquals(61, rows().size)

        open.events.deleteAll()
        open.events.down = true
        assertEquals(false, open.processing.sweep())
        assertEquals("an unavailable history drops nothing", 61, rows().size)
        open.events.down = false
        assertTrue(open.processing.sweep())

        assertStates(created to DecisionState.DONE)
        assertEquals(mapOf(DecisionState.DONE to 1), open.ready.counts)
    }

    /** The decision that the post was updating is gone, so it may have been about money. */
    @Test
    fun aPostUnderAKeyWhoseRowWasSweptIsAskedAbout() = test {
        val open = started()
        val first = open.record(clone(SyntheticReplay.line(22), 0, key = "kept", keepWhen = true))
        open.walk()
        open.processing.dismiss(setOf(first.id))
        open.events.deleteAll()
        assertTrue(open.processing.sweep())
        assertTrue(rows().isEmpty())

        val later = open.record(clone(SyntheticReplay.line(22), 1_000, key = "kept", keepWhen = true))

        assertEquals(0, open.run().created())
        assertEquals(DecisionState.TASK, state(later))
    }

    @Test
    fun aPageGivesTheRowsOfAStateNewestFirst() = test {
        val open = started()
        val events = List(3) { open.record(event()) }
        open.run()
        val first = open.processing.page(DecisionState.UNMATCHED, limit = 2)
        assertEquals(listOf(events[2].id, events[1].id), first.entries.map { it.eventId })
        val rest = open.processing.page(DecisionState.UNMATCHED, first.next, 2)
        assertEquals(listOf(events[0].id), rest.entries.map { it.eventId })
        assertEquals(null, rest.next)
        val position = (rest.entries.single().decision as DecisionLookup.Found).decision.position
        assertTrue(position != null)
    }

    /** A blob in the place of the ID cannot be read as a text. */
    @Test
    fun aRowWithADamagedIdDoesNotEndTheListEarly() = test {
        val open = started()
        val events = List(4) { open.record(event()) }
        open.run()
        sql("UPDATE event_decisions SET event_id = x'0102' WHERE event_id = ?", events[2].id)
        val first = open.processing.page(DecisionState.UNMATCHED, limit = 2)
        assertEquals(listOf(events[3].id), first.entries.map { it.eventId })
        val rest = open.processing.page(DecisionState.UNMATCHED, first.next, 2)
        assertEquals(listOf(events[1].id, events[0].id), rest.entries.map { it.eventId })
        assertEquals(null, rest.next)
    }

    /** The index still says that the row waits, while its ID reads as NULL. */
    @Test
    fun aDamagedRowDoesNotHoldUpWhatWaitsBehindIt() = test {
        val open = started()
        val events = List(3) { open.record(event()) }
        open.walk()
        close(open)
        zeroFirstRecordHeader(file, "event_decisions")
        val again = open().also { it.processing.open() }
        assertEquals(events.drop(1).map { it.id }, again.processing.next(3))
        assertEquals(
            events.drop(1).map { it.id }.reversed(),
            again.processing.page(DecisionState.WAITING, limit = 3).entries.map { it.eventId },
        )
    }

    @Test
    fun theNextOnesAreTheOldestThatCanBeDecided() = test {
        val open = started()
        val events = List(3) { open.record(event()) }
        open.walk()
        assertEquals(events.take(2).map { it.id }, open.processing.next(2))
    }
}
