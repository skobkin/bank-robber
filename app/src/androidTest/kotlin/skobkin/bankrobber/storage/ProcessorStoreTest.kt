package skobkin.bankrobber.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.rules.SyntheticReplay
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.rules.gold
import skobkin.bankrobber.finance.transactions.NoLookupSource
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.Evaluator
import skobkin.bankrobber.processing.JobGate
import skobkin.bankrobber.processing.JobPlatform
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.processing.Processor
import java.io.File
import java.util.concurrent.CountDownLatch

/** The processor on real stores, held where an owner or a switch can come in between. */
@RunWith(AndroidJUnit4::class)
internal class ProcessorStoreTest : ProcessingTestBase() {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val runs = File(context.noBackupFilesDir, "test-job-runs")

    @After
    fun stop() {
        scope.cancel()
        runs.delete()
    }

    private object NoJobs : JobPlatform {
        override fun pending() = false
        override fun schedule() = true
    }

    private inner class Driven(val open: Open, evaluator: Evaluator = ::evaluate) {
        val gate = JobGate(NoJobs, runs)
        val processor = Processor(
            open.processing,
            open.events,
            open.finance,
            open.rules,
            NoLookupSource,
            open.store.changes,
            { optIn(file) },
            gate,
            scope,
            evaluator,
        )

        /** Lets the processor work until it comes to rest. */
        suspend fun drain() {
            val rest = CompletableDeferred<Unit>()
            gate.onStartJob { rest.complete(Unit) }
            rest.await()
        }
    }

    /** Stops the first evaluation after it was made, until [release]. */
    private class Held : Evaluator {
        val reached = CompletableDeferred<Unit>()
        private val released = CountDownLatch(1)
        private var first = true

        fun release() = released.countDown()

        override fun invoke(
            event: CapturedEvent,
            rules: skobkin.bankrobber.finance.rules.CompiledRules,
            catalog: skobkin.bankrobber.finance.FinanceCatalog,
            complete: Boolean,
            lookups: skobkin.bankrobber.finance.transactions.LookupState,
            checkpoint: () -> Unit,
        ): skobkin.bankrobber.finance.rules.Evaluation {
            val evaluation = evaluate(event, rules, catalog, complete, lookups, checkpoint)
            if (first) {
                first = false
                reached.complete(Unit)
                released.await()
            }
            return evaluation
        }
    }

    /** A failed commit has the store read everything again, which raises its changes. */
    @Test
    fun aCommitThatFailedIsNotTriedAgainBeforeTheDelay() = test {
        fresh()
        val open = started()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val failing: Evaluator = { event, rules, catalog, complete, lookups, checkpoint ->
            if (!first.complete(Unit)) second.complete(Unit)
            faults[commits + 1] = Fault.FAILS_INSTEAD
            evaluate(event, rules, catalog, complete, lookups, checkpoint)
        }
        val event = open.record(22)
        Driven(open, failing).processor.signal()
        first.await()

        // Well inside the first delay, and far longer than a round takes.
        assertNull(withTimeoutOrNull(2_000) { second.await() })
        assertEquals(1, open.decision(event).attempts)
    }

    @Test
    fun whatWasRecordedDuringAnUnmadeSwitchIsNeverPreparedAlsoAfterARestart() = test {
        fresh()
        val first = started()
        sql("ALTER TABLE processing RENAME TO hidden")
        first.finance.update { it.setInstitutionArchived(SyntheticReplay.wallet, true) }
        val during = first.record(22)
        first.finance.update { it.setInstitutionArchived(SyntheticReplay.wallet, false) }
        sql("ALTER TABLE hidden RENAME TO processing")
        val open = restart(first)

        Driven(open).run {
            processor.signal()
            drain()
        }

        assertTrue(open.all().isEmpty())
        assertEquals(DecisionState.UNCERTAIN, state(during))
    }

    /** S04 */
    @Test
    fun activationPauseAndAWorkerThatLagsCreateOnlyWhatWasContinued() = test {
        val open = stocked()
        open.record(14)
        val held = Held()
        val driven = Driven(open, held)
        open.switch(on())
        open.record(22)
        driven.processor.signal()
        held.reached.await()
        open.switch(on().copy(paused = true))
        held.release()
        driven.drain()
        open.record(27)
        driven.processor.signal()
        driven.drain()
        assertTrue(open.all().isEmpty())

        open.switch(on())
        driven.processor.switched()
        driven.drain()
        assertTrue("what waited goes on only by the button", open.all().isEmpty())
        open.processing.processPending()
        driven.processor.switched()
        driven.drain()

        assertEquals(1, open.all().size)
        assertEquals(listOf(SyntheticReplay.line(22).id), links())
    }

    /** The save comes in between the walk and the commit: the event must not be left waiting. */
    @Test
    fun anUpdateSavedByHandDuringTheEvaluationHasTheEarlierPostAskedAbout() = test {
        fresh()
        val open = started()
        val held = Held()
        val driven = Driven(open, held)
        val first = open.record(22)
        driven.processor.signal()
        held.reached.await()
        val later = open.record(clone(first, 1_000, key = first.key, keepWhen = true))
        open.save(open.proposal(later), later)
        held.release()
        driven.drain()

        assertEquals(1, open.all().size)
        assertEquals(DecisionState.TASK, state(first))
    }

    private fun staleEvaluation(change: suspend Open.() -> Unit) = test {
        fresh()
        val open = started()
        val held = Held()
        val driven = Driven(open, held)
        open.record(22)
        driven.processor.signal()
        held.reached.await()
        open.change()
        held.release()
        driven.drain()

        assertTrue(open.all().isEmpty())
        assertTrue(links().isEmpty())
    }

    /** S19 */
    @Test
    fun aRuleDisabledAfterTheEvaluationCreatesNothing() = staleEvaluation {
        val matched = evaluated(SyntheticReplay.line(22).id).matched.single()
        val stored = (rules.state.value as RulesState.Ready).rules.single { it.rule.id == matched }
        rules.setEnabled(matched, stored.revision, false)
    }

    @Test
    fun anAppUnlinkedAfterTheEvaluationCreatesNothing() = staleEvaluation {
        finance.update { it.unlinkPackage(SyntheticReplay.wallet, SyntheticReplay.WALLET_APP) }
    }

    @Test
    fun anAccountArchivedAfterTheEvaluationCreatesNothing() = staleEvaluation {
        finance.update { it.setAccountArchived(gold, true) }
    }

    @Test
    fun processingTurnedOffAfterTheEvaluationCreatesNothing() = staleEvaluation {
        switch(ProcessingSettings())
    }
}
