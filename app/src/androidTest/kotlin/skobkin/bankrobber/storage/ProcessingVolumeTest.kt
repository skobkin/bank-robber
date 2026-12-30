package skobkin.bankrobber.storage

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.SyntheticReplay
import skobkin.bankrobber.finance.rules.black
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.transactions.NoLookupSource
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.Evaluator
import skobkin.bankrobber.processing.JobGate
import skobkin.bankrobber.processing.JobPlatform
import skobkin.bankrobber.processing.Processor
import skobkin.bankrobber.ui.finance.processing.NotificationListViewModel
import skobkin.bankrobber.ui.finance.processing.ReviewSources
import skobkin.bankrobber.ui.finance.processing.reviewItems
import skobkin.bankrobber.ui.finance.processing.toReview
import skobkin.bankrobber.ui.finance.transactions.ListFilter
import skobkin.bankrobber.ui.finance.transactions.TransactionListViewModel
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private const val EVENTS = 1_000
private const val TAG = "ProcessingVolume"
private const val TIMEOUT = 2_400_000L

/**
 * S28: a burst of purchases and backlogs of a thousand rows, on real stores with the real processor. Only
 * counts are asserted. Times depend on the device and are only reported, in the log under [TAG].
 */
@RunWith(AndroidJUnit4::class)
internal class ProcessingVolumeTest : ProcessingTestBase() {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val runs = File(context.noBackupFilesDir, "test-volume-job-runs")
    private val processors = mutableListOf<Running>()
    private val screens = mutableListOf<Screens>()

    @After
    fun stopAll() {
        runBlocking {
            screens.forEach { it.close() }
            processors.forEach { it.stop() }
        }
        runs.delete()
    }

    private object NoJobs : JobPlatform {
        override fun pending() = false
        override fun schedule() = true
    }

    /** The walks and looks for work of the processor, and its reloads. */
    private class Calls {
        val walks = AtomicInteger()
        val reloads = AtomicInteger()
    }

    private class CountingProcessing(
        private val real: ProcessingRepository,
        private val calls: Calls,
    ) : ProcessingRepository by real {
        override suspend fun walk(limit: Int): Walk {
            calls.walks.incrementAndGet()
            return real.walk(limit)
        }
    }

    private class CountingFinance(
        private val real: FinanceRepository,
        private val calls: Calls,
        private val spent: AtomicLong,
    ) : FinanceRepository by real {
        override suspend fun retry() {
            calls.reloads.incrementAndGet()
            val start = System.nanoTime()
            real.retry()
            spent.addAndGet(System.nanoTime() - start)
        }
    }

    private inner class Running(val open: Open) {
        private val job = Job()
        private val scope = CoroutineScope(job + Dispatchers.Default)
        val calls = Calls()
        val reloading = AtomicLong()
        val evaluations = AtomicInteger()

        /** The time of each evaluation, to tell whether the work slows down as it goes. */
        val evaluatedAt = CopyOnWriteArrayList<Long>()
        private val gate = JobGate(NoJobs, runs)
        private val evaluator: Evaluator = { event, rules, catalog, complete, lookups, checkpoint ->
            evaluations.incrementAndGet()
            evaluatedAt += SystemClock.elapsedRealtime()
            evaluate(event, rules, catalog, complete, lookups, checkpoint)
        }
        val processor = Processor(
            CountingProcessing(open.processing, calls),
            open.events,
            CountingFinance(open.finance, calls, reloading),
            open.rules,
            NoLookupSource,
            open.store.changes,
            { optIn(file) },
            gate,
            scope,
            evaluator,
        )

        init {
            processors += this
        }

        /** Lets the processor work until it comes to rest; says whether it asks to be run again. */
        suspend fun drain(): Boolean {
            val rest = CompletableDeferred<Boolean>()
            gate.onStartJob { rest.complete(it) }
            return rest.await()
        }

        suspend fun stop() = job.cancelAndJoin()
    }

    private fun volume(block: suspend () -> Unit) = runBlocking { withTimeout(TIMEOUT) { block() } }

    private fun purchase(index: Int, line: Int = 22) = clone(SyntheticReplay.line(line), index * 1_000L)

    private suspend fun Open.recordAll(events: List<CapturedEvent>) = events.forEach { record(it) }

    private fun count(table: String, where: String = "1"): Int = database { db ->
        db.rawQuery("SELECT COUNT(*) FROM $table WHERE $where", null).use {
            it.moveToFirst()
            it.getInt(0)
        }
    }

    private fun Open.context(what: String) = log(
        "$what; ${Build.MODEL}, API ${Build.VERSION.SDK_INT}, " +
            "${(rules.state.value as RulesState.Ready).rules.size} rules",
    )

    private suspend fun assertPrepared(open: Open, events: List<CapturedEvent>) {
        val ids = events.map { it.id }.toSet()
        // One call takes a few hundred IDs at most.
        assertEquals("captured", events.size, ids.chunked(500).sumOf { open.events.existing(it.toSet())!!.size })
        assertEquals("created", events.size, count("transactions"))
        assertEquals("automatic creates await review", events.size, open.transactions.counts()[Review.NEEDS_REVIEW])
        assertEquals("approved", 0, open.transactions.counts()[Review.APPROVED])
        assertEquals("links", events.size, count("transaction_events"))
        assertEquals("linked events", ids, links().toSet())
        assertEquals("decisions", events.size, count("event_decisions", "state = 'DONE'"))
        assertEquals("no other rows, so nothing to decide or left", events.size, count("event_decisions"))
        assertEquals(emptyList<String>(), open.processing.next())
        assertEquals(Walk.NOTHING, open.processing.walk())
    }

    @Test
    fun aBurstThroughFailuresCancellationsAndRestartsIsPreparedExactlyOnce() = volume {
        var open = started()
        open.context("burst of $EVENTS with failures")
        val events = List(EVENTS) { purchase(it + 1) }
        open.recordAll(events)

        val start = SystemClock.elapsedRealtime()
        var evaluated = 0
        repeat(6) {
            // The first of them hit commits of the walk, the later ones those of decisions.
            faults[commits + 7] = Fault.FAILS_INSTEAD
            faults[commits + 40] = Fault.FAILS_AFTERWARDS
            faults[commits + 90] = Fault.FAILS_INSIDE
            faults[commits + 130] = Fault.DIES_AFTERWARDS
            val running = Running(open)
            running.processor.signal()
            while (running.evaluations.get() < 120) {
                delay(20)
                // A failed run waits before it tries again; a signal makes it go on at once.
                if (!running.processor.state.value.running) running.processor.signal()
            }
            running.stop()
            evaluated += running.evaluations.get()
            open = restart(open)
        }
        val left = count("event_decisions", "state = 'WAITING'")
        assertTrue("the restarts found work left", left > 0)
        val failed = faults.keys.count { it <= commits }
        assertTrue("commits failed in every round", failed >= 18)
        faults.clear()

        val last = Running(open)
        assertEquals(false, last.drain())
        log(
            "burst with 6 restarts and $failed failed commits: ${SystemClock.elapsedRealtime() - start} ms, " +
                "${evaluated + last.evaluations.get()} evaluations, $left waiting at the last restart, " +
                "$commits commits in all",
        )
        assertPrepared(open, events)
    }

    @Test
    fun captureAndDrainTimesAndTheRestAfterTheDrain() = volume {
        val open = started()
        open.context("capture and drain")
        val running = Running(open)
        running.drain()

        // Idle: the processor rests before each one.
        val idle = mutableListOf<Long>()
        val first = List(101) { purchase(it + 1) }
        for ((index, event) in first.withIndex()) {
            val start = System.nanoTime()
            open.events.append(event)
            running.processor.signal()
            val took = System.nanoTime() - start
            if (index == 0) log("first capture after the start: ${ms(took)} ms") else idle += took
            running.drain()
        }
        distribution("capture, processor at rest", idle)

        val backlog = List(EVENTS) { purchase(1_000 + it) }
        open.recordAll(backlog)
        running.evaluatedAt.clear()
        val start = SystemClock.elapsedRealtime()
        running.processor.signal()
        assertEquals(false, running.drain())
        val took = SystemClock.elapsedRealtime() - start
        log("drain of $EVENTS: $took ms, ${took.toDouble() / EVENTS} ms per event")
        quarters(start, running.evaluatedAt)

        val under = List(EVENTS) { purchase(3_000 + it) }
        val late = List(200) { purchase(5_000 + it) }
        open.recordAll(under)
        val busy = mutableListOf<Long>()
        var whileBusy = 0
        running.processor.signal()
        for (event in late) {
            if (running.processor.state.value.running) whileBusy++
            val from = System.nanoTime()
            open.events.append(event)
            running.processor.signal()
            busy += System.nanoTime() - from
            // Notifications arrive one by one; this spreads them over the drain.
            delay(100)
        }
        running.drain()
        distribution("capture under load, $whileBusy of ${late.size} while the processor worked", busy)
        assertPrepared(open, first + backlog + under + late)

        fun snapshot() = listOf(
            running.calls.walks.get(), running.evaluations.get(), commits, keys.lookups,
            open.store.changes.value.toInt(), running.calls.reloads.get(),
        )
        fun told(what: String, before: List<Int>) {
            val moved = snapshot().zip(before) { now, then -> now - then }
            log(
                "$what: ${moved[0]} walks, ${moved[1]} evaluations, ${moved[2]} finance writes, " +
                    "${moved[3]} key lookups, ${moved[4]} changes, ${moved[5]} store reloads",
            )
            assertEquals("$what: evaluations, writes, lookups, changes, reloads", List(5) { 0 }, moved.drop(1))
        }
        var before = snapshot()
        // Nothing wakes a processor at rest; this only gives one that would the time to show it.
        delay(2_000)
        told("2 s without a signal", before)
        assertEquals("no run without a signal", before[0], running.calls.walks.get())
        for (signal in 1..5) {
            before = snapshot()
            running.processor.signal()
            running.drain()
            told("signal $signal after the drain", before)
        }
        before = snapshot()
        val from = System.nanoTime()
        assertEquals(false, running.drain())
        log("one empty job run: ${ms(System.nanoTime() - from)} ms")
        told("empty job run", before)
    }

    @Test
    fun aBacklogOfAThousandWaitingRows() = volume {
        val open = started()
        open.context("$EVENTS waiting rows")
        val events = List(EVENTS) { purchase(it + 1) }
        open.recordAll(events)
        timed("walk of $EVENTS events") { open.walk() }
        assertEquals(EVENTS, open.ready.counts[DecisionState.WAITING])

        repeat(3) { timed("next() with $EVENTS offered rows, call ${it + 1}") { open.processing.next() } }
        timed("counts of the items with no task") { reviewItems(open.processing) }

        open.switch(on(emptyList()))
        assertEquals(emptyList<String>(), timed("next() with $EVENTS rows not offered, first call") {
            open.processing.next()
        })
        timed("next() with $EVENTS rows not offered, second call") { open.processing.next() }
        open.switch(on())
        timed("processPending() with $EVENTS waiting rows, one hold of the lock") { open.processing.processPending() }
        timed("next() after it, first call") { open.processing.next() }

        val running = Running(open)
        val start = SystemClock.elapsedRealtime()
        assertEquals(false, running.drain())
        log("drain of $EVENTS walked and continued rows: ${SystemClock.elapsedRealtime() - start} ms")
        assertPrepared(open, events)
    }

    @Test
    fun aBacklogOfAThousandItemsToDecide() = volume {
        val open = stocked(rules = listOf<Rule>(SyntheticReplay.fromSavings))
        open.switch(on(listOf(SyntheticReplay.bank)))
        open.context("$EVENTS items to decide")
        val events = List(EVENTS) { purchase(it + 1, line = 1) }
        open.recordAll(events)

        val screens = Screens(open)
        val running = Running(open)
        val start = SystemClock.elapsedRealtime()
        assertEquals(false, running.drain())
        log("drain of $EVENTS into items, screens open: ${SystemClock.elapsedRealtime() - start} ms")
        screens.awaitItems(EVENTS)
        screens.report("while $EVENTS events became items")
        screens.close()
        running.stop()
        assertEquals(EVENTS, open.ready.counts[DecisionState.TASK])
        assertEquals(0, count("transactions"))

        repeat(3) {
            timed("count of $EVENTS items (dashboard and list)") {
                assertEquals(EVENTS, reviewItems(open.processing).size)
            }
        }
        timed("Waiting list page of 50") { open.processing.page(DecisionState.TASK, null, 50) }
        repeat(3) { timed("item() among $EVENTS") { open.processing.item(events[it].id) } }
        repeat(3) { timed("dismiss() of one among $EVENTS") { open.processing.dismiss(setOf(events[it].id)) } }
        val proposal = open.proposal(events[3])
        val byHand = open.save(proposal.copy(destination = proposal.primary.copy(accountId = black)), events[3])
        for (index in 4..6) {
            val revision = (open.transactions.find(byHand.transaction.id) as TransactionLookup.Found).stored.revision
            timed("linkEvidence() of one among $EVENTS") {
                open.processing.linkEvidence(setOf(events[index].id), byHand.transaction.id, revision)
            }
        }
        timed("processPending() with $EVENTS items and nothing waiting") { open.processing.processPending() }
        timed("next() with $EVENTS items and nothing waiting") { open.processing.next() }
        assertEquals(EVENTS - 7, open.ready.counts[DecisionState.TASK])
    }

    @Test
    fun whatTheOpenScreensReloadWhileABacklogDrains() = volume {
        val open = started()
        open.context("screens open while $EVENTS drain")
        val events = List(EVENTS) { purchase(it + 1) }
        open.recordAll(events)
        open.walk()

        val screens = Screens(open)
        screens.awaitLoaded()
        screens.reset()
        val changes = open.store.changes.value
        val running = Running(open)
        val start = SystemClock.elapsedRealtime()
        assertEquals(false, running.drain())
        log(
            "drain of $EVENTS with three screens open: ${SystemClock.elapsedRealtime() - start} ms, " +
                "${open.store.changes.value - changes} changes",
        )
        screens.awaitTransactions(EVENTS)
        screens.report("while $EVENTS rows drain")
        screens.close()
        assertPrepared(open, events)
    }

    @Test
    fun reloadsWhileTheStoreCannotBeUsed() = volume {
        var open = started()
        open.context("store that cannot be used")
        open.record(purchase(1))
        open = restart(open)
        close(open)
        keys.failing = Int.MAX_VALUE
        open = open()
        val running = Running(open)

        val taps = mutableListOf<Long>()
        val lookups = keys.lookups
        repeat(100) {
            val start = System.nanoTime()
            open.events.append(purchase(10 + it))
            running.processor.signal()
            taps += System.nanoTime() - start
            delay(100)
        }
        while (running.processor.state.value.running) delay(20)
        val reloads = running.calls.reloads.get()
        log(
            "100 notifications while the key is unavailable: $reloads store reloads, " +
                "${ms(running.reloading.get()) / reloads.coerceAtLeast(1)} ms each, " +
                "${keys.lookups - lookups} key lookups",
        )
        distribution("capture while the store cannot be used", taps)
        assertTrue(reloads in 1..100)
        running.stop()
        keys.failing = 0
    }

    /**
     * The three screens that would be open, with what each of them reads counted and timed. What the rows in
     * view read besides, as the list shows them, is not in it.
     */
    private inner class Screens(private val open: Open) {
        private val list = Load("transaction list")
        private val dashboard = Load("dashboard")
        private val waiting = Load("Waiting list")
        private val scope = CoroutineScope(Job() + Dispatchers.Default)
        private val models = mutableListOf<ViewModel>()

        @Volatile
        private var toReview: Int? = null
        private val listModel: TransactionListViewModel

        init {
            screens += this
            listModel = runBlocking {
                withContext(Dispatchers.Main) {
                    val model = TransactionListViewModel(
                        open.finance,
                        CountedTransactions(open.transactions, list),
                        SavedStateHandle(),
                        ListFilter.NEEDS_REVIEW,
                        ReviewSources(
                            CountedProcessing(open.processing, list),
                            open.events,
                            open.finance,
                            open.rules,
                            NoLookupSource,
                        ),
                    )
                    models += model
                    models += NotificationListViewModel(
                        open.finance,
                        CountedProcessing(open.processing, waiting),
                        CountedEvents(open.events, waiting),
                        open.store.changes,
                        DecisionState.WAITING,
                    )
                    model
                }
            }
            scope.launch {
                toReview(
                    { true },
                    open.finance,
                    CountedTransactions(open.transactions, dashboard),
                    CountedProcessing(open.processing, dashboard),
                ).collect { toReview = it }
            }
        }

        suspend fun awaitLoaded() = await { listModel.shown?.loading == false && toReview != null }

        suspend fun awaitItems(count: Int) = await { listModel.items?.size == count && toReview == count }

        suspend fun awaitTransactions(count: Int) = await {
            listModel.shown?.counts?.get(Review.NEEDS_REVIEW) == count && toReview == count
        }

        private suspend fun await(done: () -> Boolean) {
            while (!withContext(Dispatchers.Main) { done() }) delay(20)
        }

        fun reset() = listOf(list, dashboard, waiting).forEach { it.reset() }

        fun report(what: String) = listOf(list, dashboard, waiting).forEach { it.report(what) }

        suspend fun close() {
            scope.cancel()
            withContext(Dispatchers.Main) { models.forEach { it.viewModelScope.cancel() } }
        }
    }

    /** The loads of one screen: one starts with each of its first reads, and its time is that of all reads. */
    private class Load(private val name: String) {
        private val loads = AtomicInteger()
        private val spent = AtomicLong()
        private val longest = AtomicLong()

        suspend fun <T> read(starts: Boolean = false, block: suspend () -> T): T {
            if (starts) loads.incrementAndGet()
            val start = System.nanoTime()
            return block().also {
                val took = System.nanoTime() - start
                spent.addAndGet(took)
                longest.accumulateAndGet(took, ::maxOf)
            }
        }

        fun reset() {
            loads.set(0)
            spent.set(0)
            longest.set(0)
        }

        fun report(what: String) {
            val count = loads.get()
            Log.i(
                TAG,
                "$name $what: $count loads, ${spent.get() / 1_000_000} ms in all, " +
                    "${spent.get() / 1_000_000.0 / count.coerceAtLeast(1)} ms per load, " +
                    "longest read ${longest.get() / 1_000_000} ms",
            )
        }
    }

    /** `counts` begins a load of the list and of the dashboard. */
    private class CountedTransactions(
        private val real: TransactionRepository,
        private val load: Load,
    ) : TransactionRepository by real {
        override suspend fun counts() = load.read(starts = true) { real.counts() }

        override suspend fun page(query: TransactionQuery, after: Cursor?, limit: Int) =
            load.read { real.page(query, after, limit) }
    }

    /** The first page of a state begins a load of the Waiting list; elsewhere it is one of its reads. */
    private class CountedProcessing(
        private val real: ProcessingRepository,
        private val load: Load,
    ) : ProcessingRepository by real {
        override suspend fun page(state: DecisionState, after: Long?, limit: Int) =
            load.read(starts = state == DecisionState.WAITING && after == null) { real.page(state, after, limit) }
    }

    private class CountedEvents(
        private val real: EventRepository,
        private val load: Load,
    ) : EventRepository by real {
        override suspend fun find(eventId: String) = load.read { real.find(eventId) }
    }

    private fun log(line: String) {
        Log.i(TAG, line)
    }

    private fun ms(nanos: Long) = nanos / 1_000_000.0

    private fun distribution(what: String, nanos: List<Long>) {
        val sorted = nanos.sorted()
        log(
            "$what (${sorted.size}): median ${ms(sorted[sorted.size / 2])} ms, " +
                "95th ${ms(sorted[sorted.size * 95 / 100])} ms, maximum ${ms(sorted.last())} ms",
        )
    }

    private fun quarters(start: Long, at: List<Long>) {
        val marks = listOf(start) + (1..4).map { at[at.size * it / 4 - 1] }
        log("time of each quarter of the drain: ${marks.zipWithNext { a, b -> b - a }} ms")
    }

    private inline fun <T> timed(what: String, block: () -> T): T {
        val start = System.nanoTime()
        return block().also { log("$what: ${ms(System.nanoTime() - start)} ms") }
    }
}
