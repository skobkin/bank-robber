package skobkin.bankrobber.ui.finance.rules

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.ErrorReason
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.RulePlace
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.storage.RulesState

/** Everything a comparison is made from besides the notifications. */
data class ComparisonInput(
    val draft: RuleDraft,
    val rules: RulesState.Ready,
    val catalog: FinanceCatalog,
    val catalogComplete: Boolean,
    val lookups: LookupState,
) {
    override fun toString(): String = "ComparisonInput"
}

/** What the draft would do to one notification. One that fits several is listed under the first. */
enum class Change { ERROR, EXCLUDED, LOST, NEW, CHANGED, OTHER }

/**
 * A notification that would be treated differently. [values] are those that would be read differently, and
 * [error] is why it could not be checked any more.
 */
data class Difference(
    val eventId: String,
    val before: Outcome,
    val after: Outcome,
    val values: Set<Value>,
    val transfer: Boolean,
    val error: ErrorReason?,
) {
    override fun toString(): String = "Difference($before, $after)"
}

/**
 * The comparison of the [compared] notifications of [packageName]: how many ended how with the saved rules
 * and with the draft, and which would change. [errors] are why some could not be checked with the draft.
 * [unreadable] counts records of the whole history, as their app is unknown.
 */
data class ComparisonResult(
    val packageName: String,
    val compared: Int,
    val before: Map<Outcome, Int>,
    val after: Map<Outcome, Int>,
    val differences: Map<Change, List<Difference>>,
    val errors: Set<ErrorReason>,
    val unreadable: Int = 0,
    val stopped: Boolean = false,
    /** Notifications recorded later have a higher number than this. */
    val newestSeq: Long = 0,
    /** Notifications that could be checked neither with the saved rules nor with the draft. */
    val unchecked: Int = 0,
    /** The saved version of the draft is for another app, whose notifications are not compared. */
    val savedForOtherApp: Boolean = false,
) {
    override fun toString(): String = "ComparisonResult"

    fun arrivedSince(history: HistorySnapshot): Int =
        history.events.count { it.seq > newestSeq && it.event.packageName == packageName }
}

/** Why a draft cannot be compared. */
enum class Refusal { NO_APP, NO_INSTITUTION, MISTAKES }

/** Why there is no comparison. [LOST]: one was made before the app was closed, and it is not kept. */
enum class Idle { NONE, CANCELLED, DISCARDED, LOST, FAILED }

sealed interface ComparisonState {
    data class Idle(val why: skobkin.bankrobber.ui.finance.rules.Idle) : ComparisonState

    /** For the history to be there; [read] counts what is so far. */
    data class Waiting(val read: StateFlow<Int>) : ComparisonState

    /** An outage keeps the history from being loaded. The comparison goes on once it is over. */
    data object Stopped : ComparisonState

    data class Running(val total: Int, val done: StateFlow<Int>) : ComparisonState

    data class Refused(val why: Refusal) : ComparisonState

    /** [toggled] are the lists that are not open or closed as they would be by themselves. */
    data class Done(val result: ComparisonResult, val toggled: Set<Change> = emptySet()) : ComparisonState
}

private val Outcome.matches: Boolean get() = this == Outcome.COMPLETE || this == Outcome.REVIEW

private fun Transaction.valueOf(value: Value): Any? = when (value) {
    Value.TYPE -> type
    Value.SETTLEMENT -> settlement
    // Without an amount the currency is only that of the account.
    Value.BOOKED -> primary.money.takeIf { it.amount != null }
    Value.RECEIVED -> destination.money.takeIf { it.amount != null }
    Value.ORIGINAL -> original
    Value.ACCOUNT -> primary.accountId
    Value.CARD -> primary.cardId
    Value.TO_ACCOUNT -> destination.accountId
    Value.TO_CARD -> destination.cardId
    Value.MERCHANT -> merchant
    Value.DESCRIPTION -> description
    Value.PAYEE -> payee
    Value.CATEGORY -> category
    Value.BUDGET_TAG -> budgetTag
    Value.LABELS -> labels
}

/** What is open about [value], without the rules that are named for it. */
private fun Evaluation.open(value: Value?) =
    openPoints.filter { it.value == value }.map { listOf(it.reason, it.candidates, it.raw, it.issue) }.toSet()

internal fun changedValues(before: Evaluation, after: Evaluation): Set<Value> = Value.entries.filterTo(HashSet()) {
    before.proposal?.valueOf(it) != after.proposal?.valueOf(it) || before.open(it) != after.open(it)
}

/** Null if the draft would leave the notification as it is. */
internal fun changeOf(before: Evaluation, after: Evaluation): Change? {
    val was = before.outcome
    val now = after.outcome
    return when {
        was.matches && now.matches -> Change.CHANGED.takeIf {
            was != now || changedValues(before, after).isNotEmpty() || before.open(null) != after.open(null)
        }
        was == now -> null
        now == Outcome.ERROR -> Change.ERROR
        now == Outcome.EXCLUDED -> Change.EXCLUDED
        was.matches -> Change.LOST
        now.matches -> Change.NEW
        else -> Change.OTHER
    }
}

/** Compiles the patterns: not for the main thread. */
private fun refusalOf(draft: RuleDraft): Refusal? {
    if (draft.packageName.isBlank()) return Refusal.NO_APP
    if (draft.institutionId == null) return Refusal.NO_INSTITUTION
    // Everything that saving refuses, but for the name, which changes no result.
    val errors = (draft.toRule() as? DraftResult.Refused)?.errors.orEmpty()
    return Refusal.MISTAKES.takeIf { errors.any { it.place() != RulePlace.Name } }
}

/**
 * Evaluates [events] with the saved rules and with the draft in the place of its saved version. The draft
 * has to make a rule. [checkpoint] throws once the result is no longer wanted; [progress] is told how many
 * events are done.
 */
internal fun compare(
    input: ComparisonInput,
    events: List<CapturedEvent>,
    checkpoint: () -> Unit,
    progress: (Int) -> Unit,
): ComparisonResult {
    val draft = checkNotNull(input.draft.previewRule())
    val saved = input.rules.rules.map { it.rule }
    val unreadable = input.rules.unreadable.map { it.institutionId }
    val current = CompiledRules.of(saved, unreadable)
    val drafted = CompiledRules.of(saved.filter { it.id != draft.id } + draft, unreadable)
    val before = HashMap<Outcome, Int>()
    val after = HashMap<Outcome, Int>()
    val differences = HashMap<Change, MutableList<Difference>>()
    val errors = HashSet<ErrorReason>()
    var unchecked = 0
    events.forEachIndexed { index, event ->
        checkpoint()
        fun evaluated(rules: CompiledRules) =
            evaluate(event, rules, input.catalog, input.catalogComplete, input.lookups, checkpoint)
        val was = evaluated(current)
        val now = evaluated(drafted)
        before.merge(was.outcome, 1, Int::plus)
        after.merge(now.outcome, 1, Int::plus)
        now.error?.let(errors::add)
        if (was.outcome == Outcome.ERROR && now.outcome == Outcome.ERROR) unchecked++
        changeOf(was, now)?.let { change ->
            differences.getOrPut(change) { ArrayList() } += Difference(
                event.id,
                was.outcome,
                now.outcome,
                if (change == Change.CHANGED) changedValues(was, now) else emptySet(),
                transfer = was.proposal?.type == TransactionType.TRANSFER ||
                    now.proposal?.type == TransactionType.TRANSFER,
                now.error,
            )
        }
        progress(index + 1)
    }
    return ComparisonResult(
        draft.packageName,
        events.size,
        before,
        after,
        differences,
        errors,
        unchecked = unchecked,
        savedForOtherApp = saved.any { it.id == draft.id && it.packageName != draft.packageName },
    )
}

internal typealias ComparisonRun =
    (ComparisonInput, List<CapturedEvent>, () -> Unit, (Int) -> Unit) -> ComparisonResult

/**
 * The comparison of the draft with the history, made on request and on [dispatcher]. It is kept until one
 * of its inputs changes. [earlier] says that one was made which is not there any more, and [onDone] notes
 * that for another time. Used from the thread of [scope] only.
 */
class HistoryComparison(
    private val scope: CoroutineScope,
    private val history: Flow<HistorySnapshot>,
    private val dispatcher: CoroutineDispatcher,
    earlier: Boolean,
    private val onDone: () -> Unit,
    private val run: ComparisonRun = ::compare,
) {
    private val mutable = MutableStateFlow<ComparisonState>(
        ComparisonState.Idle(if (earlier) Idle.LOST else Idle.NONE),
    )
    val state: StateFlow<ComparisonState> = mutable.asStateFlow()

    /** What a comparison would be made from now, and what the last one was. */
    private var shown: ComparisonInput? = null
    private var made: ComparisonInput? = null
    private var job: Job? = null

    fun show(input: ComparisonInput?) {
        shown = input
        if (input == made) return
        when (mutable.value) {
            is ComparisonState.Waiting, is ComparisonState.Running, is ComparisonState.Done -> {
                job?.cancel()
                mutable.value = ComparisonState.Idle(Idle.DISCARDED)
            }
            is ComparisonState.Refused, ComparisonState.Stopped -> {
                job?.cancel()
                mutable.value = ComparisonState.Idle(Idle.NONE)
            }
            is ComparisonState.Idle -> Unit
        }
    }

    /** Starts over if there is nothing to look at, not even why an earlier result is gone. */
    fun startIfNew() {
        val current = mutable.value
        val nothing = current is ComparisonState.Refused || current == ComparisonState.Stopped ||
            current == ComparisonState.Idle(Idle.NONE) || current == ComparisonState.Idle(Idle.CANCELLED)
        if (nothing) start()
    }

    fun start() {
        val input = shown ?: return
        job?.cancel()
        made = input
        val read = MutableStateFlow(0)
        val waiting = ComparisonState.Waiting(read)
        mutable.value = waiting
        job = scope.launch {
            try {
                val snapshot = history
                    .onEach {
                        read.value = it.events.size
                        mutable.value = if (it.loading && it.stopped) ComparisonState.Stopped else waiting
                    }
                    .first { !it.loading }
                val outcome = made(input, snapshot)
                mutable.value = outcome
                if (outcome is ComparisonState.Done) onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Dropped: its message may quote a notification.
                mutable.value = ComparisonState.Idle(Idle.FAILED)
            }
        }
    }

    /** Opens or closes a list of the result; a new result has them as at first. */
    fun toggle(change: Change) {
        val current = mutable.value as? ComparisonState.Done ?: return
        val toggled = if (change in current.toggled) current.toggled - change else current.toggled + change
        mutable.value = current.copy(toggled = toggled)
    }

    fun cancel() {
        val current = mutable.value
        if (current !is ComparisonState.Waiting && current !is ComparisonState.Running) return
        job?.cancel()
        mutable.value = ComparisonState.Idle(Idle.CANCELLED)
    }

    private suspend fun made(input: ComparisonInput, snapshot: HistorySnapshot): ComparisonState {
        // The one list both sets of rules are given; what arrives later is not part of it.
        val (refusal, events) = withContext(dispatcher) {
            val events = snapshot.events.map { it.event }.filter { it.packageName == input.draft.packageName.trim() }
            refusalOf(input.draft) to events
        }
        if (refusal != null) return ComparisonState.Refused(refusal)
        val done = MutableStateFlow(0)
        mutable.value = ComparisonState.Running(events.size, done)
        val result = withContext(dispatcher) {
            val running = currentCoroutineContext()
            run(input, events, { running.ensureActive() }) { done.value = it }
        }
        return ComparisonState.Done(
            result.copy(
                unreadable = snapshot.unreadableCount,
                stopped = snapshot.stopped,
                newestSeq = snapshot.events.maxOfOrNull { it.seq } ?: 0,
            ),
        )
    }
}
