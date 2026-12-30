package skobkin.bankrobber.processing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.storage.Committed
import skobkin.bankrobber.storage.EvaluationInputs
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.OptIn
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.storage.Walk
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

typealias Evaluator = (CapturedEvent, CompiledRules, FinanceCatalog, Boolean, LookupState, () -> Unit) -> Evaluation

/** What a screen shows of the processor; counts come from [ProcessingState]. */
data class ProcessorState(val running: Boolean = false, val retryUnavailable: Boolean = false)

/** How long after a temporary failure it is tried again in the process, before it is left to the job. */
private val RETRY_DELAYS = longArrayOf(5_000, 30_000)

private const val BATCH = 16
private const val EVALUATIONS_AGAIN = 3

/** Repairs of a switch in one run; a walk that keeps asking for one gets nowhere. */
private const val SWITCH_REPAIRS = 3

// What woke the processor.
private const val SIGNAL = 1
private const val RECOVERY = 2
private const val JOB = 4
private const val CHANGE = 8
private const val RETRY = 16

/** What is a reason to load a store again that could not be used: all but a change, which a load is too. */
private const val RELOADS = SIGNAL or RECOVERY or JOB or RETRY

/**
 * The only one that drives the walk over new events, their evaluation and the commit of each decision. One
 * consumer in [scope], which must live as long as the process, takes the signals one run at a time.
 *
 * While background processing was never set up, finance.db is neither created nor opened here.
 */
class Processor(
    private val processing: ProcessingRepository,
    private val events: EventRepository,
    private val finance: FinanceRepository,
    private val rules: RuleRepository,
    private val lookups: LookupSource,
    /** Rises with every write of the finance store, also with those of the processor. */
    private val changes: StateFlow<Long>,
    private val optIn: suspend () -> OptIn,
    private val gate: JobGate,
    private val scope: CoroutineScope,
    private val evaluator: Evaluator = ::evaluate,
) : JobWork {
    private val wakes = Channel<Unit>(Channel.CONFLATED)
    private val causes = AtomicInteger()
    private val running = MutableStateFlow(false)

    val state: StateFlow<ProcessorState> = combine(running, gate.retryUnavailable, ::ProcessorState)
        .stateIn(scope, SharingStarted.Eagerly, ProcessorState())

    /**
     * What need not be asked again until the next switch. Null if nothing is known. While everything is [OFF]
     * a change is still looked at: it may be a notification that the owner linked, which the walk notes.
     */
    private enum class Known { SET_UP, OFF, NEVER }

    private var known: Known? = null
    private var switches = 0
    private val sweepDue = AtomicBoolean(true)

    /** The job was stopped and was the only reason to go on. */
    @Volatile
    private var stopped = false

    // [wanted] and [atRest] go together with the causes, under the lock of this processor.

    /** There was a signal since the processor came to rest, so the job is not the only reason to run. */
    private var wanted = false

    /** Nothing is left: the last run ended well and no other began. */
    private var atRest = false

    private val openedByOwner = AtomicBoolean()

    /** The [changes] up to here were seen by a walk, or are what a failed round wrote itself. */
    @Volatile
    private var seen = 0L

    private var compiled: Pair<RulesState.Ready, CompiledRules>? = null

    /** [held] are the events that were tried and stay as they are, also in the rounds before the next delay. */
    private class Run(val held: MutableSet<String>) {
        var failed = false
        var progressed = false

        /** The stores cannot be used, so no further event is tried. */
        var unusable = false

        /** A sweep that did not work is not tried twice in one round. */
        var sweepFailed = false

        /** The [changes] before the last walk. */
        var mark = 0L
    }

    private class Stopped : RuntimeException()

    init {
        gate.work = this
        // A store that fails and comes back with the same content is no news; [changes] tells of it.
        watch(finance.state.filterIsInstance<FinanceState.Ready>()) { switched() }
        watch(rules.state.filterIsInstance<RulesState.Ready>()) { signal() }
        watch(lookups.state) { signal() }
        // The owner's work on one event can free another. The state tells whether the store is usable.
        scope.launch {
            changes.drop(1).collect { if (it > seen && finance.state.value is FinanceState.Ready) wake(CHANGE) }
        }
        scope.launch { consume() }
    }

    /** A notification was saved, or the owner changed or asked for something. Never throws or waits. */
    @Synchronized
    fun signal() {
        atRest = false
        wanted = true
        stopped = false
        wake(SIGNAL)
    }

    /** The look for left work when the process starts or the listener connects. */
    @Synchronized
    fun recover() {
        atRest = false
        stopped = false
        wake(RECOVERY)
    }

    /** As [signal], after something that can switch banks on or off, or set processing up or back. */
    fun switched() {
        forget()
        signal()
    }

    /** As [signal], after events were deleted. */
    fun deleted() {
        sweepDue.set(true)
        switched()
    }

    /** The owner opened the app or asked for the work: the job's count of fruitless runs starts anew. */
    fun opened() {
        openedByOwner.set(true)
        signal()
    }

    @Synchronized
    override fun jobStarted() {
        atRest = false
        stopped = false
        wake(JOB)
    }

    @Synchronized
    override fun jobStopped(): Boolean {
        if (!wanted && !atRest) stopped = true
        return !atRest
    }

    private fun wake(cause: Int) {
        causes.getAndUpdate { it or cause }
        wakes.trySend(Unit)
    }

    @Synchronized
    private fun forget() {
        switches++
        known = null
    }

    @Synchronized
    private fun remember(what: Known, at: Int) {
        if (switches == at) known = what
    }

    /** Signals every other value of [values], but not the first one, which the opening of the storage brings. */
    private fun watch(values: Flow<Any>, changed: () -> Unit) {
        scope.launch { values.distinctUntilChanged().drop(1).collect { changed() } }
    }

    private suspend fun consume() {
        var progressed = false
        for (wake in wakes) {
            var causes = causes.getAndSet(0)
            if (!due(causes)) continue
            busy()
            running.value = true
            var held = mutableSetOf<String>()
            var job = gate.job()
            var run = round(causes, causes, held)
            progressed = progressed || run.progressed
            var attempt = 0
            while (run.failed && !stopped && attempt < RETRY_DELAYS.size) {
                // At once, so that the work is not lost with the process.
                gate.ensure(recovery = causes and SIGNAL == 0)
                running.value = false
                // The end is fixed here: what arrives meanwhile gets its own round and does not move it.
                val delayed = scope.launch { delay(RETRY_DELAYS[attempt]) }
                while (!over(delayed)) {
                    val arrived = this.causes.getAndSet(0)
                    if (!due(arrived)) continue
                    causes = causes or arrived
                    running.value = true
                    job = gate.job()
                    progressed = round(causes, arrived, held).progressed || progressed
                    running.value = false
                }
                running.value = true
                attempt++
                held = mutableSetOf()
                val fresh = this.causes.getAndSet(0) or RETRY
                causes = causes or fresh
                job = gate.job()
                run = round(causes, fresh, held)
                progressed = progressed || run.progressed
            }
            if (run.failed && !stopped) gate.ensure(recovery = causes and SIGNAL == 0)
            running.value = false
            // With another signal waiting, the work is not at rest yet. A failed run ends all the same.
            if (!rest(clean = !run.failed) && !run.failed) continue
            gate.finished(run.failed, progressed, job)
            progressed = false
        }
    }

    /** Waits for the end of [delayed] or for a wake, and says which it was; the end goes first. */
    private suspend fun over(delayed: Job): Boolean = select {
        delayed.onJoin { true }
        wakes.onReceive { false }
    }

    @Synchronized
    private fun busy() {
        atRest = false
    }

    /** Whether there is something to do for [causes]; a change that a walk has seen already is nothing. */
    private fun due(causes: Int): Boolean = causes != 0 && !(causes == CHANGE && changes.value <= seen)

    @Synchronized
    private fun rest(clean: Boolean): Boolean {
        if (due(causes.get())) return false
        wanted = false
        atRest = clean && !stopped
        return true
    }

    /** Never throws, unless the processor itself is cancelled. */
    private suspend fun round(causes: Int, fresh: Int, held: MutableSet<String>): Run {
        if (openedByOwner.getAndSet(false)) gate.reset()
        val run = Run(held)
        try {
            run(causes, fresh, run)
        } catch (e: Throwable) {
            // A CancellationException that leaked out of a callee must not end the only consumer.
            currentCoroutineContext().ensureActive()
            run.failed = !keyLost()
        }
        // What a failed round wrote is nothing new.
        if (run.failed || keyLost()) seen = changes.value
        return run
    }

    private suspend fun run(causes: Int, fresh: Int, run: Run) {
        if (stopped) return
        val at: Int
        val before: Known?
        synchronized(this) {
            at = switches
            before = known
        }
        when (before) {
            Known.NEVER -> return
            Known.OFF -> {
                if (causes and CHANGE == 0) return
                // Not at rest again before this has worked, also for a retry.
                remember(Known.SET_UP, at)
            }
            Known.SET_UP -> Unit
            null -> when (optIn()) {
                OptIn.NO -> {
                    remember(Known.NEVER, at)
                    return
                }
                OptIn.UNKNOWN -> {
                    ensureJob(causes)
                    run.failed = true
                    return
                }
                OptIn.YES -> remember(Known.SET_UP, at)
            }
        }
        ensureJob(causes)
        if (!openStore(fresh, run)) return
        if (processing.state.value == ProcessingState.Damaged) return
        var repairs = 0
        while (!stopped && !run.unusable) {
            run.mark = changes.value
            while (!stopped) {
                when (processing.walk()) {
                    Walk.MORE -> run.progressed = true
                    Walk.NOTHING -> break
                    Walk.SWITCH_OPEN -> if (++repairs > SWITCH_REPAIRS || !processing.completeSwitch()) {
                        return fail(run)
                    }
                    Walk.UNAVAILABLE -> return fail(run)
                }
            }
            if (stopped) return
            seen = run.mark
            if (!run.sweepFailed && sweepDue.getAndSet(false)) sweep(run)
            val found = processing.next(BATCH + run.held.size).filterNot { it in run.held }
            if (found.isEmpty()) break
            // A change alone brings no job with it, as a signal does.
            if (causes and (SIGNAL or RECOVERY or JOB) == 0) gate.ensure()
            for (eventId in found) {
                if (stopped || run.unusable) break
                decide(eventId, run)
            }
        }
        if (!run.failed && !stopped && allOff()) remember(Known.OFF, at)
    }

    private suspend fun sweep(run: Run) {
        var swept = false
        try {
            swept = processing.sweep()
        } finally {
            if (!swept) sweepDue.set(true)
        }
        if (!swept) {
            run.sweepFailed = true
            fail(run)
        }
    }

    /** The job is there before the work, so that a process that dies in it is started again. */
    private fun ensureJob(causes: Int) {
        when {
            causes and SIGNAL != 0 -> gate.ensure()
            causes and RECOVERY != 0 -> gate.ensure(recovery = true)
        }
    }

    private suspend fun openStore(fresh: Int, run: Run): Boolean {
        processing.open()
        finance.open()
        val usable = { finance.state.value is FinanceState.Ready && rules.state.value !is RulesState.Unavailable }
        if (fresh and RELOADS != 0 && !usable() && !keyLost()) {
            finance.retry()
        }
        val ready = finance.state.value is FinanceState.Ready && rules.state.value is RulesState.Ready
        if (!ready) fail(run)
        return ready
    }

    private fun fail(run: Run) {
        // A lost key stays lost, so there is nothing to try again.
        if (!keyLost()) run.failed = true
    }

    private fun keyLost(): Boolean =
        finance.state.value == FinanceState.Unavailable(StorageProblem.KEY_LOST) ||
            events.status.value.problem == StorageProblem.KEY_LOST

    private suspend fun decide(eventId: String, run: Run) {
        try {
            var again = 0
            while (!stopped) {
                val inputs = inputs() ?: return unusable(run)
                val evaluation = evaluation(eventId, inputs) ?: return unusable(run)
                when (processing.commit(eventId, evaluation, inputs)) {
                    Committed.EvaluateAgain -> if (++again > EVALUATIONS_AGAIN) break
                    Committed.Waits -> {
                        // What was written since the walk, such as a save by hand, may be why: walk again first.
                        if (changes.value == run.mark) run.held += eventId
                        return
                    }
                    Committed.Failed -> break
                    Committed.Unavailable -> return unusable(run)
                    is Committed.Created, is Committed.Decided, Committed.TakenByOwner, Committed.Dropped,
                    Committed.Handled, Committed.Blocked -> {
                        run.progressed = true
                        return
                    }
                }
            }
            if (stopped) return
        } catch (_: Stopped) {
            return
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
        }
        run.held += eventId
        fail(run)
    }

    private fun unusable(run: Run) {
        run.unusable = true
        fail(run)
    }

    private fun inputs(): EvaluationInputs? {
        val catalog = finance.state.value as? FinanceState.Ready ?: return null
        val ready = rules.state.value as? RulesState.Ready ?: return null
        return EvaluationInputs(catalog, ready, lookups.state.value)
    }

    /**
     * What [inputs] make of the event, without any lock. Null if the event history cannot be used. One that
     * cannot be read, or whose evaluation failed in a way it does not name, is a problem of that event;
     * one that is gone gets the same, and the commit drops it.
     */
    private suspend fun evaluation(eventId: String, inputs: EvaluationInputs): Evaluation? {
        val event = when (val found = events.find(eventId)) {
            is EventLookup.Found -> found.event.event
            EventLookup.Missing, EventLookup.Unreadable -> return Evaluation(Outcome.ERROR)
            EventLookup.Unavailable -> return null
        }
        return try {
            val catalog = inputs.catalog
            evaluator(event, compiled(inputs.rules), catalog.catalog, !catalog.readOnly, inputs.lookups) {
                if (stopped || !scope.isActive) throw Stopped()
            }
        } catch (e: Stopped) {
            throw e
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            Evaluation(Outcome.ERROR)
        }
    }

    private fun compiled(state: RulesState.Ready): CompiledRules {
        compiled?.let { (of, rules) -> if (of == state) return rules }
        val rules = state.rules.map { it.rule }
        return CompiledRules.of(rules, state.unreadable.map { it.institutionId }).also { compiled = state to it }
    }

    /** No bank is on and no switch is open, so only a switch can bring work. */
    private fun allOff(): Boolean {
        val ready = processing.state.value as? ProcessingState.Ready ?: return false
        val settings = ready.settings
        val on = settings.default == ProcessingMode.PREPARE || ProcessingMode.PREPARE in settings.institutions.values
        return !ready.switching && (settings.paused || !on)
    }
}
