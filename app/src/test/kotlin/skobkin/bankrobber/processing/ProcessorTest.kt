package skobkin.bankrobber.processing

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule as TestRule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import skobkin.bankrobber.capture.event
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.Purpose
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.transactions.LookupSnapshot
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.Committed
import skobkin.bankrobber.storage.Counterparts
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.DecisionPage
import skobkin.bankrobber.storage.EvaluationInputs
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRead
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.Item
import skobkin.bankrobber.storage.OptIn
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.storage.StorageStatus
import skobkin.bankrobber.storage.StoredRule
import skobkin.bankrobber.storage.Walk
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.rules.FakeRuleRepository
import java.io.File
import java.util.UUID

@kotlin.OptIn(ExperimentalCoroutinesApi::class)
class ProcessorTest {
    @get:TestRule
    val folder = TemporaryFolder()

    private val rule = Rule(
        id = RuleId.random(),
        name = "Example",
        institutionId = InstitutionId.random(),
        packageName = "com.example.bank",
        purpose = Purpose.OPERATION,
    )
    private val world = World()
    private val jobs = FakeJobs()
    private val finance = FakeFinanceRepository()
    private val rules = MutableStateFlow<RulesState>(RulesState.Ready(emptyList()))
    private val lookups = MutableStateFlow<LookupState>(LookupState.NotConfigured)
    private val finishes = mutableListOf<Boolean>()

    private var optIns = 0
    private var optIn: suspend () -> OptIn = { OptIn.YES }
    private var evaluator: Evaluator = ::evaluate
    private lateinit var gate: JobGate

    private fun TestScope.processor(released: Boolean = true): Processor {
        gate = JobGate(jobs, File(folder.root, "job-runs"))
        if (released) gate.release()
        val processor = Processor(
            world,
            world.events,
            object : FinanceRepository by finance {
                override suspend fun retry() {
                    finance.retry()
                    world.onRetry()
                }
            },
            object : RuleRepository by FakeRuleRepository() {
                override val state = rules
            },
            object : LookupSource {
                override val state = lookups
            },
            world.changes,
            {
                optIns++
                world.at("optIn")
                optIn().also { world.at("after optIn") }
            },
            gate,
            backgroundScope,
            { event, compiled, catalog, complete, lookup, checkpoint ->
                evaluator(event, compiled, catalog, complete, lookup, checkpoint)
            },
        )
        runCurrent()
        return processor
    }

    private fun TestScope.signalled(processor: Processor) {
        processor.signal()
        runCurrent()
    }

    private fun TestScope.wait(seconds: Int) {
        advanceTimeBy(seconds * 1000L)
        runCurrent()
    }

    /** How many events were committed when each job run was finished. */
    private val committedAtFinish = mutableListOf<Int>()

    private fun startJob() {
        gate.onStartJob {
            finishes += it
            committedAtFinish += world.committed.size
        }
    }

    private fun gateAt(point: String): CompletableDeferred<Unit> {
        val release = CompletableDeferred<Unit>()
        var first = true
        world.hooks += { here ->
            if (here == point && first) {
                first = false
                release.await()
            }
        }
        return release
    }

    private fun once(point: String, action: suspend () -> Unit) {
        var done = false
        world.hooks += { here ->
            if (here == point && !done) {
                done = true
                action()
            }
        }
    }

    @Test
    fun aSignalHasTheEventWalkedEvaluatedAndCommitted() = runTest {
        val processor = processor()
        val id = world.append()
        signalled(processor)

        assertEquals(listOf(id), world.committed)
        assertEquals(1, jobs.scheduled)
        assertFalse(processor.state.value.running)
    }

    @Test
    fun withoutOptInNothingOfTheStoreIsOpenedAndNoJobIsMade() = runTest {
        optIn = { OptIn.NO }
        val processor = processor()
        world.append()
        signalled(processor)
        world.append()
        signalled(processor)

        assertEquals(listOf("optIn"), world.calls)
        assertEquals(1, optIns)
        assertEquals(0, jobs.scheduled)
        assertEquals(FinanceState.Loading, finance.state.value)
    }

    @Test
    fun whatWasNotOptedInIsAskedAgainAfterASwitch() = runTest {
        var answer = OptIn.NO
        optIn = { answer }
        val processor = processor()
        signalled(processor)

        answer = OptIn.YES
        val id = world.append()
        processor.switched()
        runCurrent()

        assertEquals(listOf(id), world.committed)
    }

    @Test
    fun anAnswerThatASwitchOvertookIsNotRemembered() = runTest {
        var answer = OptIn.NO
        optIn = { answer }
        val release = gateAt("after optIn")
        val processor = processor()
        processor.signal()
        runCurrent()

        answer = OptIn.YES
        val id = world.append()
        processor.switched()
        release.complete(Unit)
        runCurrent()

        assertEquals(listOf(id), world.committed)
    }

    @Test
    fun anUnknownAnswerIsNotRememberedAndIsAskedAgain() = runTest {
        var answer = OptIn.UNKNOWN
        optIn = { answer }
        val processor = processor()
        val id = world.append()
        signalled(processor)
        assertEquals(listOf("optIn"), world.calls)

        answer = OptIn.YES
        wait(5)

        assertEquals(listOf(id), world.committed)
    }

    @Test
    fun everythingOffAndNothingLeftCostsNothingUntilASwitch() = runTest {
        world.settings = ProcessingSettings()
        val processor = processor()
        signalled(processor)
        world.calls.clear()
        val scheduled = jobs.scheduled
        jobs.listed = false

        world.append()
        signalled(processor)
        assertEquals(emptyList<String>(), world.calls)
        assertEquals(scheduled, jobs.scheduled)

        world.settings = World.ON
        processor.switched()
        runCurrent()
        val later = world.append()
        signalled(processor)

        assertTrue(later in world.committed)
    }

    /** What the owner saved by hand is looked at although nothing is on. */
    @Test
    fun aChangeWhileEverythingIsOffIsLookedAtOnce() = runTest {
        world.settings = ProcessingSettings()
        val processor = processor()
        signalled(processor)
        world.calls.clear()
        val scheduled = jobs.scheduled

        world.changes.value++
        runCurrent()
        wait(600)

        assertEquals(1, world.count("walk"))
        assertEquals(scheduled, jobs.scheduled)
    }

    @Test
    fun aChangeThatFailedWhileEverythingIsOffIsTriedAgain() = runTest {
        world.settings = ProcessingSettings()
        val processor = processor()
        signalled(processor)
        world.calls.clear()

        world.walkAnswers += Walk.UNAVAILABLE
        world.changes.value++
        runCurrent()
        wait(5)

        assertEquals(2, world.count("walk"))
    }

    @Test
    fun aChangeWithoutOptInOpensNothing() = runTest {
        optIn = { OptIn.NO }
        val processor = processor()
        signalled(processor)
        finance.open()

        world.changes.value++
        runCurrent()

        assertEquals(listOf("optIn"), world.calls)
    }

    /** As the commit that finds a notification saved by hand meanwhile. */
    @Test
    fun aRowThatWaitsAfterAChangeIsAskedAgain() = runTest {
        var saved = false
        world.answers = {
            if (saved) {
                Committed.Decided(DecisionState.DONE)
            } else {
                saved = true
                world.changes.value++
                Committed.Waits
            }
        }
        val processor = processor()
        val id = world.append()
        signalled(processor)

        assertEquals(listOf(id), world.committed)
    }

    @Test
    fun everythingOffWithAFailedWalkIsNotRemembered() = runTest {
        world.settings = ProcessingSettings()
        world.walkAnswers += Walk.UNAVAILABLE
        val processor = processor()
        signalled(processor)
        world.calls.clear()

        wait(5)

        assertTrue("walk" in world.calls)
    }

    @Test
    fun everythingOffWithAFailedSweepIsNotRemembered() = runTest {
        world.settings = ProcessingSettings()
        world.sweeps = false
        val processor = processor()
        signalled(processor)
        world.calls.clear()

        world.sweeps = true
        wait(5)

        assertTrue("sweep" in world.calls)
    }

    /** A change that freed a row: no signal schedules the job, so the failure has to. */
    @Test
    fun aFailureAfterAChangeAloneIsLeftWithAJob() = runTest {
        signalled(processor())
        val scheduled = jobs.scheduled
        jobs.listed = false
        world.answers = { Committed.Failed }
        world.free()
        runCurrent()

        assertEquals(1, world.count("commit"))
        assertEquals(scheduled + 1, jobs.scheduled)
    }

    @Test
    fun aChangeAloneDoesNotLoadAStoreAgain() = runTest {
        val processor = processor()
        signalled(processor)
        rules.value = RulesState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
        runCurrent()
        wait(600)
        val loaded = finance.retries

        world.free()
        runCurrent()

        assertEquals(loaded, finance.retries)
    }

    @Test
    fun anEventThatArrivesDuringTheLastEmptyCheckIsNotLeft() = runTest {
        val first = world.append()
        val release = gateAt("after empty next")
        val processor = processor()
        processor.signal()
        runCurrent()

        val second = world.append()
        processor.signal()
        release.complete(Unit)
        runCurrent()

        assertEquals(listOf(first, second), world.committed)
        assertTrue(world.left().isEmpty())
    }

    @Test
    fun aSignalIsNotLostAtAnyPlaceOfTheLoop() {
        fun run(at: Int): Int {
            var places = 0
            runTest {
                val test = ProcessorTest().also { it.folder.create() }
                test.run {
                    world.sweeps = true
                    world.append()
                    var injected: String? = null
                    val processor = processor()
                    world.hooks += {
                        if (places++ == at) {
                            injected = world.append()
                            processor.signal()
                        }
                    }
                    processor.deleted()
                    runCurrent()
                    assertTrue("lost at place $at", world.left().isEmpty())
                    if (at >= 0) assertTrue("$at", injected in world.committed)
                }
                test.folder.delete()
            }
            return places
        }
        val places = run(-1)
        assertTrue(places > 8)
        repeat(places) { run(it) }
    }

    @Test
    fun anExceptionOfTheEvaluationMakesAProblemOfThatEventOnly() = runTest {
        val bad = world.append()
        val good = world.append()
        evaluator = { event, compiled, catalog, complete, lookup, checkpoint ->
            if (event.id == bad) throw IllegalStateException("boom")
            evaluate(event, compiled, catalog, complete, lookup, checkpoint)
        }
        signalled(processor())
        signalled(processor())

        assertEquals(Outcome.ERROR, world.evaluations.getValue(bad).outcome)
        assertEquals(Outcome.UNMATCHED, world.evaluations.getValue(good).outcome)
    }

    @Test
    fun aCancellationThatLeaksFromACalleeDoesNotEndTheProcessor() = runTest {
        val bad = world.append()
        evaluator = { _, _, _, _, _, _ -> throw CancellationException("not ours") }
        val processor = processor()
        signalled(processor)
        assertEquals(Outcome.ERROR, world.evaluations.getValue(bad).outcome)

        evaluator = ::evaluate
        val next = world.append()
        signalled(processor)

        assertTrue(next in world.committed)
    }

    @Test
    fun anExceptionOfAnyCallIsATemporaryFailureAndTheProcessorGoesOn() {
        for (call in listOf("optIn", "open", "walk", "next", "find", "commit", "sweep")) {
            runTest {
                val test = ProcessorTest().also { it.folder.create() }
                test.run {
                    world.sweeps = true
                    val id = world.append()
                    once(call) { throw IllegalStateException("boom") }
                    val processor = processor()
                    processor.signal()
                    runCurrent()
                    wait(5)

                    assertEquals(call, listOf(id), world.committed)
                }
                test.folder.delete()
            }
        }
    }

    @Test
    fun temporaryFailuresAreRetriedAfterFiveAndThirtySecondsAndThenLeftToTheJob() = runTest {
        world.walkAnswers += List(10) { Walk.UNAVAILABLE }
        val processor = processor()
        jobs.result = false
        signalled(processor)
        assertEquals(1, world.count("walk"))
        assertTrue(jobs.scheduled >= 1)
        assertTrue(processor.state.value.retryUnavailable)

        wait(4)
        assertEquals(1, world.count("walk"))
        wait(1)
        assertEquals(2, world.count("walk"))
        wait(29)
        assertEquals(2, world.count("walk"))
        wait(1)
        assertEquals(3, world.count("walk"))
        wait(600)
        assertEquals(3, world.count("walk"))
    }

    @Test
    fun aJobRunThatKeepsFailingIsFinishedAsFailedAfterTheRetries() = runTest {
        world.walkAnswers += List(10) { Walk.UNAVAILABLE }
        processor()
        startJob()
        runCurrent()
        assertTrue(finishes.isEmpty())

        wait(35)

        assertEquals(listOf(true), finishes)
    }

    @Test
    fun aSuccessfulJobRunIsFinishedAtOnce() = runTest {
        processor()
        val id = world.append()
        startJob()
        runCurrent()

        assertEquals(listOf(id), world.committed)
        assertEquals(listOf(false), finishes)
    }

    @Test
    fun aSignalDuringAJobRunSchedulesAFreshJob() = runTest {
        val release = gateAt("after empty next")
        val processor = processor()
        world.append()
        startJob()
        runCurrent()
        jobs.listed = true

        world.append()
        processor.signal()
        release.complete(Unit)
        runCurrent()

        assertEquals(2, world.committed.size)
        assertEquals(listOf(false), finishes)
        assertEquals("not finished while a signal waits", listOf(2), committedAtFinish)
        assertEquals(1, jobs.scheduled)
    }

    @Test
    fun whatTheJobItselfCommitsSchedulesNoOtherJob() = runTest {
        processor()
        world.append()
        startJob()
        runCurrent()

        assertEquals(listOf(false), finishes)
        assertEquals(0, jobs.scheduled)
    }

    @Test
    fun aLostKeyIsNoTemporaryFailure() = runTest {
        finance.stored = FinanceState.Unavailable(StorageProblem.KEY_LOST)
        processor()
        startJob()
        runCurrent()
        assertEquals(listOf(false), finishes)

        wait(600)

        assertEquals(0, finance.retries)
        assertEquals(0, world.count("walk"))
    }

    @Test
    fun aStoreThatCouldNotBeOpenedIsTriedAgain() = runTest {
        finance.stored = FinanceState.Unavailable(StorageProblem.KEYSTORE_UNAVAILABLE)
        val processor = processor()
        val id = world.append()
        signalled(processor)
        assertTrue(world.committed.isEmpty())

        finance.stored = FinanceState.Ready(FinanceCatalog())
        wait(5)

        assertEquals(listOf(id), world.committed)
    }

    @Test
    fun aStoreThatStaysUnusableDoesNotKeepTheProcessorBusy() = runTest {
        rules.value = RulesState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
        val processor = processor()
        world.append()
        // As the real store does at every reload.
        world.onRetry = { world.changes.value++ }
        signalled(processor)
        wait(600)
        val seen = world.calls.size

        wait(3600)

        assertEquals(seen, world.calls.size)
    }

    @Test
    fun aStoppedRunFinishesItsCommitAndStartsNoFurtherEvent() = runTest {
        val release = gateAt("commit")
        val processor = processor()
        val first = world.append()
        world.append()
        startJob()
        runCurrent()

        assertTrue(gate.onStopJob())
        release.complete(Unit)
        runCurrent()
        wait(600)

        assertEquals(listOf(first), world.committed)
        assertTrue(finishes.isEmpty())

        signalled(processor)
        assertEquals(2, world.committed.size)
    }

    @Test
    fun aRunThatOtherWorkWantsIsNotStoppedWithTheJob() = runTest {
        val release = gateAt("commit")
        val processor = processor()
        world.append()
        world.append()
        startJob()
        runCurrent()
        processor.signal()

        assertTrue(gate.onStopJob())
        release.complete(Unit)
        runCurrent()

        assertEquals(2, world.committed.size)
    }

    @Test
    fun aJobStoppedAfterTheWorkIsDoneAsksForNoOtherRun() = runTest {
        processor()
        startJob()
        runCurrent()

        assertFalse(gate.onStopJob())
    }

    @Test
    fun aStopEndsAnEvaluationAtItsNextCheckpoint() = runTest {
        processor()
        world.append()
        var stopped = false
        evaluator = { _, _, _, _, _, checkpoint ->
            gate.onStopJob()
            checkpoint()
            stopped = true
            Evaluation(Outcome.UNMATCHED)
        }
        startJob()
        runCurrent()

        assertFalse(stopped)
        assertTrue(world.committed.isEmpty())
        assertTrue(world.evaluations.isEmpty())
    }

    @Test
    fun evaluationIsRepeatedAtMostThreeTimesAndLaterTriedAgain() = runTest {
        world.answers = { Committed.EvaluateAgain }
        val processor = processor()
        world.append()
        signalled(processor)

        assertEquals(4, world.count("commit"))
        wait(5)
        assertEquals(8, world.count("commit"))
    }

    @Test
    fun aRowThatWaitsForTheOwnerIsNotAskedAgainAndIsNoFailure() = runTest {
        world.answers = { Committed.Waits }
        val processor = processor()
        world.append()
        startJob()
        runCurrent()

        assertEquals(1, world.count("commit"))
        assertEquals(listOf(false), finishes)
        wait(600)
        assertEquals(1, world.count("commit"))
    }

    @Test
    fun rowsThatWaitDoNotHideTheOnesBehindThem() = runTest {
        val waiting = List(20) { world.append() }
        world.answers = { if (it in waiting) Committed.Waits else Committed.Decided(DecisionState.DONE) }
        val last = world.append()
        signalled(processor())

        assertTrue(last in world.committed)
    }

    @Test
    fun aCommitThatFailedIsTriedAgainAfterTheDelay() = runTest {
        var fails = true
        world.answers = { if (fails) Committed.Failed else Committed.Decided(DecisionState.DONE) }
        val processor = processor()
        world.append()
        signalled(processor)
        assertEquals(1, world.count("commit"))

        fails = false
        wait(5)

        assertEquals(2, world.count("commit"))
    }

    @Test
    fun theHistoryIsWalkedAgainBeforeEveryBatch() = runTest {
        repeat(20) { world.append() }
        signalled(processor())

        val order = world.calls.filter { it == "walk" || it == "next" }
        assertTrue(order.indices.filter { order[it] == "next" }.all { order[it - 1] == "walk" })
        assertEquals(3, world.count("next"))
    }

    @Test
    fun deletedEventsAreSweptAtTheStartAndAfterADeletion() = runTest {
        val processor = processor()
        signalled(processor)
        signalled(processor)
        assertEquals(1, world.count("sweep"))

        processor.deleted()
        runCurrent()

        assertEquals(2, world.count("sweep"))
    }

    @Test
    fun aSweepThatTheHistoryDidNotAllowIsDueStill() = runTest {
        world.sweeps = false
        val processor = processor()
        signalled(processor)

        world.sweeps = true
        wait(5)
        signalled(processor)

        assertEquals(2, world.count("sweep"))
    }

    @Test
    fun anOpenSwitchIsCompletedBeforeTheWalk() = runTest {
        world.switching = true
        val id = world.append()
        signalled(processor())

        assertEquals(listOf(id), world.committed)
        assertEquals(1, world.count("completeSwitch"))
    }

    @Test
    fun aSwitchThatCannotBeCompletedIsATemporaryFailure() = runTest {
        world.switching = true
        world.completes = false
        processor()
        startJob()
        runCurrent()
        wait(35)

        assertEquals(listOf(true), finishes)
        assertEquals(3, world.count("completeSwitch"))
    }

    @Test
    fun theRulesAreCompiledOncePerState() = runTest {
        val seen = mutableListOf<CompiledRules>()
        evaluator = { _, compiled, _, _, _, _ ->
            seen += compiled
            Evaluation(Outcome.UNMATCHED)
        }
        val processor = processor()
        world.append()
        world.append()
        signalled(processor)
        rules.value = RulesState.Ready(listOf(StoredRule(rule, 1)))
        world.append()
        signalled(processor)

        assertSame(seen[0], seen[1])
        assertNotSame(seen[1], seen[2])
    }

    @Test
    fun aChangeOfRulesCatalogOrLookupsSignals() = runTest {
        signalled(processor())
        fun walked(change: () -> Unit): Boolean {
            world.calls.clear()
            change()
            runCurrent()
            return "walk" in world.calls
        }

        assertTrue(walked { rules.value = RulesState.Ready(listOf(StoredRule(rule, 1))) })
        val institution = Institution(InstitutionId.random(), "Demo Bank")
        assertTrue(walked { finance.replace(FinanceCatalog(institutions = mapOf(institution.id to institution))) })
        assertTrue(walked { lookups.value = LookupState.Unavailable(LookupSnapshot("example", emptyList())) })
    }

    @Test
    fun recoveryAtTheStartSchedulesOnlyAfterTenSeconds() = runTest {
        val processor = processor(released = false)
        val id = world.append()
        processor.recover()
        runCurrent()

        assertEquals(listOf(id), world.committed)
        assertEquals(0, jobs.scheduled)
        gate.release()
        assertEquals(1, jobs.scheduled)
    }

    @Test
    fun aCaptureSchedulesAtOnce() = runTest {
        val processor = processor(released = false)
        signalled(processor)

        assertEquals(1, jobs.scheduled)
    }

    @Test
    fun theStateSaysWhetherItRuns() = runTest {
        val release = gateAt("walk")
        val processor = processor()
        processor.signal()
        runCurrent()
        assertTrue(processor.state.value.running)

        release.complete(Unit)
        runCurrent()
        assertFalse(processor.state.value.running)
    }

    @Test
    fun aChangeThroughTheProcessingRepositorySignalsAlsoWhenItFailed() = runTest {
        optIn = { OptIn.NO }
        val processor = processor()
        signalled(processor)
        optIn = { OptIn.YES }
        val repository = SignallingProcessing(world, processor)

        val changes: List<suspend () -> Unit> = listOf(
            { repository.change { it } },
            { repository.processPending() },
            { repository.resetToOff() },
            { repository.lookForMissed() },
            { repository.retryUnreadable() },
            { repository.dismiss(emptySet()) },
            { repository.leaveWaiting(emptySet()) },
            { repository.leaveAllUncertain() },
            { repository.markHandled(null) },
            { repository.ignoreMissed() },
            { repository.linkEvidence(emptySet(), TransactionId.random(), 1) },
        )
        for (change in changes) {
            world.calls.clear()
            change()
            runCurrent()
            assertTrue("walk" in world.calls)
        }
        world.calls.clear()
        once("change") { throw IllegalStateException("stored, or not") }
        assertTrue(runCatching { repository.change { it } }.isFailure)
        runCurrent()
        assertTrue("walk" in world.calls)
    }

    @Test
    fun whatAFailedRoundWroteDoesNotCutTheDelayShort() {
        fun check(call: String, fail: World.() -> Unit) = runTest {
            val test = ProcessorTest().also { it.folder.create() }
            test.run {
                world.fail()
                world.append()
                signalled(processor())
                assertEquals("$call at once", 1, world.count(call))
                wait(5)
                assertEquals("$call after 5 seconds", 2, world.count(call))
                wait(30)
                assertEquals("$call after 30 more", 3, world.count(call))
                wait(600)
                assertEquals("$call in the end", 3, world.count(call))
            }
            test.folder.delete()
        }
        check("walk") { walkAnswers += List(10) { Walk.UNAVAILABLE } }
        check("commit") { answers = { Committed.Failed } }
        check("commit") { answers = { Committed.Unavailable } }
        check("sweep") { sweeps = false }
        check("completeSwitch") {
            switching = true
            completes = false
        }
    }

    /** A failed write can leave the store unusable until the next reload, which the processor asks for. */
    @Test
    fun aStoreThatFlipsByTheProcessorsOwnReloadsDoesNotCutTheDelayShort() = runTest {
        val usable = finance.stored
        var flips = 0
        val processor = processor()
        // The store is open and known to be usable before it first fails.
        signalled(processor)
        world.calls.clear()
        world.walkAnswers += List(1000) { Walk.UNAVAILABLE }
        world.hooks += {
            if (it == "walk" && flips++ < 100) {
                finance.stored = FinanceState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
                finance.retry()
                finance.stored = usable
            }
        }

        signalled(processor)

        assertEquals(1, world.count("walk"))
    }

    @Test
    fun aFailingRunComesToItsEndWhateverArrives() = runTest {
        world.walkAnswers += List(1000) { Walk.UNAVAILABLE }
        val processor = processor()
        val count = File(folder.root, "job-runs")
        for (run in 1..2) {
            startJob()
            runCurrent()
            wait(20)
            processor.signal()
            runCurrent()
            assertEquals(run - 1, finishes.size)
            wait(15)
            assertEquals(List(run) { true }, finishes)
            assertEquals("$run", count.readText())
        }
    }

    @Test
    fun aSignalInTheLastRoundOfAFailingRunDoesNotKeepTheJob() = runTest {
        world.walkAnswers += List(1000) { Walk.UNAVAILABLE }
        val processor = processor()
        var walks = 0
        world.hooks += { if (it == "walk" && ++walks == 3) processor.signal() }
        startJob()
        runCurrent()

        wait(5)
        wait(30)

        assertEquals(listOf(true), finishes)
        assertEquals("the signal has a run of its own", 4, world.count("walk"))
    }

    /** With the event key gone nothing is tried again later, so what such a round wrote must be no news either. */
    @Test
    fun aFailedWriteDoesNotRepeatWhereTheEventKeyIsLost() = runTest {
        (world.events.status as MutableStateFlow).value = StorageStatus(problem = StorageProblem.KEY_LOST)
        world.switching = true
        world.completes = false
        // Ends the loop that this is about, so that the test fails instead of hanging.
        world.hooks += { if (it == "completeSwitch" && world.count("completeSwitch") > 300) world.completes = true }

        signalled(processor())

        assertEquals(1, world.count("completeSwitch"))
    }

    @Test
    fun theAttemptsOfAFailingEventFollowTheDelaysWhateverArrives() = runTest {
        val bad = world.append()
        var tries = 0
        world.answers = {
            if (it == bad) {
                tries++
                Committed.Failed
            } else {
                Committed.Decided(DecisionState.DONE)
            }
        }
        val processor = processor()
        signalled(processor)
        for (second in 1..34) {
            wait(1)
            val other = world.append()
            signalled(processor)
            assertTrue("created at once", other in world.committed)
            // The signal of the fifth second comes after its retry.
            assertEquals("at $second", if (second < 5) 1 else 2, tries)
        }

        wait(1)

        assertEquals(3, tries)
    }

    @Test
    fun aJobStoppedAtRestDoesNotStopWhatAChangeFrees() = runTest {
        signalled(processor())
        gate.onStopJob()

        world.free()
        runCurrent()

        assertEquals(emptyList<String>(), world.left())
    }

    /** The job starts after the run came to rest, so the processor is not told of it in time. */
    @Test
    fun aJobThatTheRunDidNotKnowOfIsNotFinishedByIt() = runTest {
        val release = gateAt("after empty next")
        signalled(processor())
        gate.work = object : JobWork {
            override fun jobStarted() = Unit
            override fun jobStopped() = true
        }
        startJob()

        release.complete(Unit)
        runCurrent()

        assertTrue(finishes.isEmpty())
    }

    @Test
    fun aStoppedRunThatMadeProgressStartsTheCountAnew() = runTest {
        val count = File(folder.root, "job-runs").apply { writeText("3") }
        val release = gateAt("commit")
        processor()
        world.append()
        world.append()
        startJob()
        runCurrent()

        gate.onStopJob()
        release.complete(Unit)
        runCurrent()

        assertEquals(1, world.committed.size)
        assertEquals("0", count.readText())
    }

    @Test
    fun aSweepThatThrewIsDueStill() = runTest {
        once("sweep") { throw IllegalStateException("boom") }
        signalled(processor())

        wait(5)

        assertEquals(2, world.count("sweep"))
    }

    @Test
    fun openingTheAppLeavesTheCountToTheProcessor() = runTest {
        val count = File(folder.root, "job-runs").apply { writeText("3") }
        val processor = processor()

        processor.opened()
        assertEquals("3", count.readText())
        runCurrent()

        assertEquals("0", count.readText())
    }

    /** No signal comes with an editor save that frees a row. */
    @Test
    fun aRowThatAChangeFreedHasTheJobBeforeItIsDecided() = runTest {
        signalled(processor())
        jobs.listed = false
        val before = jobs.scheduled
        var during = 0
        once("commit") { during = jobs.scheduled }

        world.free()
        runCurrent()

        assertEquals(before + 1, during)
    }

    /** The processing repository and the event history as far as the processor sees them. */
    private class World : ProcessingRepository {
        val calls = mutableListOf<String>()
        val hooks = mutableListOf<suspend (String) -> Unit>()
        val changes = MutableStateFlow(0L)
        var settings = ON
        var switching = false
        var completes = true
        var sweeps = true
        val walkAnswers = ArrayDeque<Walk>()
        var answers: (String) -> Committed = { Committed.Decided(DecisionState.DONE) }
        var onRetry: () -> Unit = {}

        private val stored = mutableMapOf<String, CapturedEvent>()
        private val unwalked = ArrayDeque<String>()
        private val waiting = mutableListOf<String>()
        val committed = mutableListOf<String>()
        val evaluations = mutableMapOf<String, Evaluation>()

        fun append(): String {
            val id = UUID.randomUUID().toString()
            stored[id] = event().copy(id = id, packageName = "com.example.bank")
            unwalked += id
            return id
        }

        fun left(): List<String> = unwalked + waiting

        /** As after the owner's work on another event: a row waits, and only the store's writes tell. */
        fun free() {
            append()
            waiting += unwalked.removeLast()
            changes.value++
        }

        /** A write that fails makes the store read everything again, which raises [changes]. */
        private fun failedWrite() {
            changes.value++
        }

        fun count(call: String) = calls.count { it == call }

        suspend fun at(point: String) {
            if (point in CALLS) calls += point
            hooks.toList().forEach { it(point) }
        }

        override val state = MutableStateFlow<ProcessingState>(ProcessingState.Loading)

        private fun publish() {
            state.value = ProcessingState.Ready(settings, switching)
        }

        override suspend fun open() {
            at("open")
            publish()
        }

        override suspend fun completeSwitch(): Boolean {
            at("completeSwitch")
            if (completes) switching = false else failedWrite()
            publish()
            return completes
        }

        override suspend fun walk(limit: Int): Walk {
            at("walk")
            // The real walk leaves the thread for its I/O, so whoever waits for it gets a turn.
            yield()
            publish()
            val answer = walkAnswers.removeFirstOrNull() ?: if (switching) {
                Walk.SWITCH_OPEN
            } else {
                repeat(minOf(limit, unwalked.size)) { waiting += unwalked.removeFirst() }
                if (unwalked.isEmpty()) Walk.NOTHING else Walk.MORE
            }
            if (answer == Walk.UNAVAILABLE) failedWrite()
            at("after walk")
            return answer
        }

        override suspend fun next(limit: Int): List<String> {
            at("next")
            val found = waiting.take(limit)
            at(if (found.isEmpty()) "after empty next" else "after next")
            return found
        }

        override suspend fun commit(eventId: String, evaluation: Evaluation, inputs: EvaluationInputs): Committed {
            at("commit")
            val answer = answers(eventId)
            if (answer is Committed.Decided) {
                waiting -= eventId
                committed += eventId
                evaluations[eventId] = evaluation
                changes.value++
            }
            if (answer == Committed.Failed || answer == Committed.Unavailable) failedWrite()
            at("after commit")
            return answer
        }

        override suspend fun sweep(): Boolean {
            at("sweep")
            if (!sweeps) failedWrite()
            return sweeps
        }

        override suspend fun change(transform: (ProcessingSettings) -> ProcessingSettings) = at("change")
        override suspend fun decision(eventId: String): DecisionLookup = DecisionLookup.Missing
        override suspend fun retryUnreadable(): Boolean = true
        override suspend fun resetToOff() = Unit
        override suspend fun lookForMissed() = Unit
        override suspend fun ignoreMissed() = Unit
        override suspend fun linkEvidence(eventIds: Set<String>, target: TransactionId, revision: Long, asItem: Boolean) =
            Unit
        override suspend fun dismiss(eventIds: Set<String>, asItem: Boolean) = Unit
        override suspend fun leaveAllUncertain() = Unit
        override suspend fun leaveWaiting(eventIds: Set<String>) = Unit
        override suspend fun markHandled(eventId: String?) = Unit
        override suspend fun processPending() = Unit
        override suspend fun page(state: DecisionState, after: Long?, limit: Int) = DecisionPage(emptyList(), null)
        override suspend fun item(eventId: String) = Item(emptyList())
        override suspend fun counterparts(proposal: Transaction) = Counterparts()

        val events: EventRepository = object : EventRepository {
            override val status = MutableStateFlow(StorageStatus())
            override val history: Flow<HistorySnapshot> = emptyFlow()

            override suspend fun find(eventId: String): EventLookup {
                at("find")
                val found = stored[eventId]?.let { EventLookup.Found(StoredEvent(1, it, null)) }
                return found ?: EventLookup.Missing
            }

            override suspend fun append(event: CapturedEvent) = Unit
            override suspend fun position(): EventPosition? = null
            override fun lastKnown(): EventPosition? = null
            override suspend fun after(position: EventPosition?, limit: Int): EventRead = EventRead.Unavailable
            override suspend fun exists(eventId: String): Boolean? = eventId in stored
            override suspend fun existing(eventIds: Set<String>): Set<String>? = eventIds.intersect(stored.keys)
            override suspend fun setComment(eventId: String, comment: String?) = Unit
            override suspend fun delete(eventId: String) = Unit
            override suspend fun deleteAll() = Unit
            override suspend fun retry() = Unit
        }

        companion object {
            val ON = ProcessingSettings(default = ProcessingMode.PREPARE)
            private val CALLS =
                setOf("optIn", "open", "completeSwitch", "walk", "next", "find", "commit", "sweep", "change")
        }
    }
}
