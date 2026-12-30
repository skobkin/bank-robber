package skobkin.bankrobber.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Every row of the job's lifecycle. */
class JobGateTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val platform = FakeJobs()
    private val work = FakeWork()
    private val finishes = mutableListOf<Boolean>()

    private val runs: File by lazy { File(folder.root, "job-runs") }

    /** A gate whose 10 seconds after the start of the process are over. */
    private fun gate(released: Boolean = true) = JobGate(platform, runs).also {
        it.work = work
        if (released) it.release()
    }

    private fun JobGate.start() = assertTrue(onStartJob { finishes += it })

    @Test
    fun workBeginningSchedulesOnce() {
        val gate = gate()
        gate.ensure()
        gate.ensure()

        assertEquals(1, platform.scheduled)
        assertFalse(gate.retryUnavailable.value)
    }

    @Test
    fun aJobInTheListIsNotScheduledAgain() {
        platform.listed = true
        val gate = gate()
        gate.ensure()
        gate.ensure(recovery = true)

        assertEquals(0, platform.scheduled)
    }

    @Test
    fun recoveryWaitsTenSecondsAfterTheStart() {
        val gate = gate(released = false)
        gate.ensure(recovery = true)
        assertEquals(0, platform.scheduled)

        gate.release()

        assertEquals(1, platform.scheduled)
    }

    @Test
    fun nothingIsScheduledAfterTenSecondsIfNothingAsked() {
        gate()

        assertEquals(0, platform.scheduled)
    }

    @Test
    fun workThatIsNotRecoveryIsScheduledAtOnce() {
        val gate = gate(released = false)
        gate.ensure()

        assertEquals(1, platform.scheduled)
    }

    @Test
    fun recoveryIsNeverScheduledIfTheJobStartedFirst() {
        val gate = gate(released = false)
        gate.ensure(recovery = true)
        gate.start()
        gate.finished(failed = false, progressed = true)
        gate.release()

        assertEquals(0, platform.scheduled)
        assertEquals(listOf(false), finishes)
    }

    @Test
    fun aRefusedScheduleIsSaidAndTriedAgain() {
        val gate = gate()
        platform.result = false
        gate.ensure()
        assertTrue(gate.retryUnavailable.value)

        platform.result = true
        gate.ensure()

        assertEquals(2, platform.scheduled)
        assertFalse(gate.retryUnavailable.value)
    }

    @Test
    fun anExceptionOfTheSchedulerIsCaughtAndTriedAgain() {
        val gate = gate()
        platform.failure = IllegalStateException("no scheduler")
        gate.ensure()
        assertTrue(gate.retryUnavailable.value)

        platform.failure = null
        gate.ensure()

        assertEquals(1, platform.scheduled)
        assertFalse(gate.retryUnavailable.value)
    }

    @Test
    fun aStartedJobWakesTheWorkAndKeepsRunning() {
        val gate = gate()
        gate.start()

        assertEquals(1, work.started)
        assertTrue(finishes.isEmpty())
    }

    @Test
    fun whileTheJobRunsNothingIsScheduled() {
        val gate = gate()
        gate.start()
        gate.ensure()

        assertEquals(0, platform.scheduled)
    }

    @Test
    fun aSignalDuringASuccessfulRunMakesAFreshScheduleAfterIt() {
        val gate = gate()
        gate.start()
        // The finished job is still in the list, as it can be right after jobFinished().
        platform.listed = true
        gate.ensure()
        gate.finished(failed = false, progressed = true)

        assertEquals(listOf(false), finishes)
        assertEquals(1, platform.scheduled)
    }

    @Test
    fun aSuccessfulRunWithNothingNotedSchedulesNothing() {
        val gate = gate()
        gate.start()
        gate.ensure(recovery = true)
        gate.finished(failed = false, progressed = false)

        assertEquals(listOf(false), finishes)
        assertEquals(0, platform.scheduled)
    }

    @Test
    fun theFinishedJobStillListedDoesNotStandForTheNextOne() {
        val gate = gate()
        gate.start()
        platform.listed = true
        gate.finished(failed = false, progressed = false)
        gate.ensure()

        assertEquals(1, platform.scheduled)
    }

    @Test
    fun aFailedRunIsLeftToTheGrowingDelay() {
        val gate = gate()
        gate.start()
        gate.ensure()
        platform.listed = true
        gate.finished(failed = true, progressed = false)
        gate.ensure()

        assertEquals(listOf(true), finishes)
        assertEquals(0, platform.scheduled)
    }

    @Test
    fun aFinishWithoutARunningJobDoesNothing() {
        val gate = gate()
        gate.finished(failed = true, progressed = false)

        assertTrue(finishes.isEmpty())
        assertEquals(0, platform.scheduled)
    }

    @Test
    fun aStoppedJobIsNeverFinishedAndAsksForAnotherRunWhileWorkIsLeft() {
        val gate = gate()
        gate.start()
        work.left = true

        assertTrue(gate.onStopJob())
        gate.finished(failed = false, progressed = true)

        assertEquals(1, work.stopped)
        assertTrue(finishes.isEmpty())
    }

    @Test
    fun aStoppedJobWithNothingLeftAsksForNoOtherRun() {
        val gate = gate()
        gate.start()
        work.left = false

        assertFalse(gate.onStopJob())
    }

    @Test
    fun aStopWithoutARunningJobStillAnswers() {
        val gate = gate()
        work.left = false

        assertFalse(gate.onStopJob())
    }

    private fun JobGate.failedRun(progressed: Boolean = false) {
        start()
        finished(failed = true, progressed = progressed)
    }

    @Test
    fun theEighthRunWithoutProgressAsksForNoMore() {
        val gate = gate()
        repeat(8) { gate.failedRun() }

        assertEquals(List(7) { true } + false, finishes)
    }

    @Test
    fun theRunsAreCountedAcrossProcesses() {
        repeat(7) { gate().failedRun() }
        gate().failedRun()

        assertEquals(false, finishes.last())
    }

    @Test
    fun progressStartsTheCountAnew() {
        val gate = gate()
        repeat(7) { gate.failedRun() }
        gate.failedRun(progressed = true)
        repeat(7) { gate.failedRun() }

        assertTrue(finishes.all { it })
    }

    @Test
    fun aSuccessfulRunStartsTheCountAnew() {
        val gate = gate()
        repeat(7) { gate.failedRun() }
        gate.start()
        gate.finished(failed = false, progressed = false)
        finishes.clear()
        repeat(7) { gate.failedRun() }

        assertTrue(finishes.all { it })
    }

    @Test
    fun progressOutsideAJobStartsTheCountAnew() {
        val gate = gate()
        repeat(7) { gate.failedRun() }
        gate.finished(failed = false, progressed = true)
        gate.failedRun()

        assertEquals(true, finishes.last())
    }

    @Test
    fun theOwnerStartsTheCountAnew() {
        val gate = gate()
        repeat(7) { gate.failedRun() }
        gate.reset()
        gate.failedRun()

        assertEquals(true, finishes.last())
    }

    @Test
    fun anUnreadableCountIsNone() {
        runs.writeText("seven")
        val gate = gate()
        gate.failedRun()

        assertEquals(listOf(true), finishes)
        assertEquals("1", runs.readText())
    }

    @Test
    fun aCountThatCannotBeWrittenBreaksNothing() {
        runs.mkdir()
        val gate = gate()
        gate.failedRun()

        assertEquals(listOf(true), finishes)
    }

    private class FakeJobs : JobPlatform {
        var listed = false
        var result = true
        var failure: Exception? = null
        var scheduled = 0

        override fun pending(): Boolean {
            failure?.let { throw it }
            return listed
        }

        override fun schedule(): Boolean {
            failure?.let { throw it }
            scheduled++
            if (result) listed = true
            return result
        }
    }

    private class FakeWork : JobWork {
        var started = 0
        var stopped = 0
        var left = false

        override fun jobStarted() {
            started++
        }

        override fun jobStopped(): Boolean {
            stopped++
            return left
        }
    }
}
