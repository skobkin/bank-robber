package skobkin.bankrobber.ui.finance.rules

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.rules.CompiledRules
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.evaluate
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.LookupState
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.Alert
import skobkin.bankrobber.storage.Counterparts
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.ItemChangedException
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.storage.TargetChangedException
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.FinanceViewModel
import skobkin.bankrobber.ui.finance.processing.AlertView
import skobkin.bankrobber.ui.finance.processing.ItemView
import skobkin.bankrobber.ui.finance.processing.differs
import skobkin.bankrobber.ui.finance.processing.openAlerts
import skobkin.bankrobber.ui.finance.transactions.Proposals
import skobkin.bankrobber.ui.finance.transactions.id
import skobkin.bankrobber.ui.finance.transactions.proposalOf

private const val SELECTED = "selectedAlert"
private const val CHOSEN = "chosenTarget"
private const val PICKED = "pickedTarget"
private const val HANDED = "handedToEditor"

/** What the saved rules make of [event] as things stand. */
internal suspend fun evaluateSaved(
    event: CapturedEvent,
    stored: RulesState.Ready,
    ready: FinanceState.Ready,
    lookups: LookupState,
    dispatcher: CoroutineDispatcher,
): Evaluation = withContext(dispatcher) {
    val running = currentCoroutineContext()
    val compiled = CompiledRules.of(stored.rules.map { it.rule }, stored.unreadable.map { it.institutionId })
    evaluate(event, compiled, ready.catalog, ready.unreadable == 0, lookups) { running.ensureActive() }
}

/** What the check of a notification shows, with everything it was made from. */
data class Checked(
    val event: CapturedEvent,
    val rules: RulesState.Ready,
    val catalog: FinanceCatalog,
    val catalogComplete: Boolean,
    val lookups: LookupState,
    /** The transactions that rest on the notification already. */
    val linked: List<TransactionEntry>,
    val evaluation: Evaluation,
    /** What background processing noted about the notification, null if that was not looked at. */
    val noted: DecisionLookup? = null,
    /** Set while it waits for a decision. */
    val item: ItemView? = null,
) {
    /** Whether the rules say something else now than was noted about the notification that is shown. */
    val differs: Boolean get() = item?.let { differs(it.shownDecision, evaluation) } == true

    override fun toString(): String = "Checked"
}

sealed interface CheckState {
    data object Loading : CheckState

    /** Something could not be read. */
    data object Failed : CheckState

    /**
     * The notification is gone or cannot be read, as [lookup] says. [open] are those of its item that still
     * wait, which only one that cannot be read has.
     */
    data class NoEvent(
        val lookup: EventLookup,
        val noted: DecisionLookup? = null,
        val open: Set<String> = emptySet(),
    ) : CheckState

    data object NoRules : CheckState

    data class Ready(val checked: Checked) : CheckState
}

/**
 * The check of one recorded notification with the saved rules. Looking writes nothing. A tap that uses the
 * result reads everything again first, and hands it over only if nothing of what is shown has changed.
 *
 * While the notification waits for a decision of the owner, its item is shown with it; see [ItemView].
 */
class RuleCheckViewModel(
    private val eventId: String,
    finance: FinanceRepository,
    private val rules: RuleRepository,
    private val events: EventRepository,
    private val transactions: TransactionRepository,
    private val lookups: LookupSource,
    private val proposals: Proposals,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val processing: ProcessingRepository? = null,
    // A screen passes the saved one; an empty one serves where nothing is restored.
    @Suppress("VisibleForTests")
    private val saved: SavedStateHandle = SavedStateHandle(),
) : FinanceViewModel(finance) {
    var check: CheckState by mutableStateOf(CheckState.Loading)
        private set

    /** True while everything is read, when [check] is not to be acted on. */
    var reading: Boolean by mutableStateOf(false)
        private set

    /** What the last tap found instead of what was shown. */
    var notice: Int? by mutableStateOf(null)
        private set

    /** Of the proposal that the editor is to be opened with, until [opened]. */
    var token: String? by mutableStateOf(null)
        private set

    /** The item was resolved by the owner, so the screen is left. */
    var leave: Boolean by mutableStateOf(false)
        private set

    /** The ID of the transaction that the owner chose to link. */
    private var chosen: String? by mutableStateOf(saved[CHOSEN])

    /** The notification the editor is about, which in an item with several is the chosen one. */
    val editorEvent: String get() = (check as? CheckState.Ready)?.checked?.event?.id ?: eventId

    /** Of the last proposal that was offered. */
    private var offered: String? = null

    /** Of the links that were last handed over. */
    private var shownLinks: String? = null

    /** An editor was asked for, and no further tap counts until the screen is looked at again. */
    private var handedOff = false

    private var tapping = false

    private var job: Job? = null

    /** When the screen comes into view. */
    fun refresh() {
        // A tap that reads already shows what it finds.
        if (tapping) return
        drop()
        notice = null
        // Not the failure of before while it is tried again.
        if (check == CheckState.Failed) check = CheckState.Loading
        run {
            check = read()
            if (resolved()) leave = true
        }
    }

    /**
     * What linking would link to: the chosen one, or the only one there is. None of several is chosen for the
     * owner.
     */
    val target: TransactionEntry.Readable?
        get() {
            val item = (check as? CheckState.Ready)?.checked?.item ?: return null
            val readable = item.targets.filterIsInstance<TransactionEntry.Readable>()
            chosen?.let { id -> return readable.find { it.id == id } }
            return readable.singleOrNull()?.takeIf { item.targets.size == 1 && !item.counterparts.more }
        }

    fun choose(transactionId: String) {
        chosen = transactionId
        saved[CHOSEN] = transactionId
    }

    /** One picked from all transactions. */
    fun pick(transactionId: String) {
        saved[PICKED] = transactionId
        choose(transactionId)
        refresh()
    }

    /** The alert of an item that the check and the editor are about. */
    fun select(alert: String) {
        saved[SELECTED] = alert
        refresh()
    }

    fun link() {
        val to = target ?: return
        val open = (check as? CheckState.Ready)?.checked?.item?.open ?: return
        decide { processing?.linkEvidence(open, TransactionId(to.id), to.stored.revision, asItem = true) }
    }

    fun dismiss() {
        val open = when (val shown = check) {
            is CheckState.Ready -> shown.checked.item?.open
            is CheckState.NoEvent -> shown.open
            else -> null
        }
        if (open.isNullOrEmpty()) return
        decide { processing?.dismiss(open, asItem = true) }
    }

    /** For a row that cannot be read, which has no other way out. */
    fun markHandled() = decide { processing?.markHandled(eventId) }

    /** Makes [change] if nothing of what is shown has changed, and then leaves. */
    private fun decide(change: suspend () -> Unit) {
        val shown = check
        if (reading || leave) return
        drop()
        notice = null
        tapping = true
        run {
            try {
                val now = read()
                if (now != shown) {
                    check = now
                    if (now != CheckState.Failed) notice = R.string.review_changed
                } else {
                    try {
                        change()
                        leave = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: ItemChangedException) {
                        check = read()
                        notice = R.string.review_changed
                    } catch (_: TargetChangedException) {
                        check = read()
                        notice = R.string.review_changed
                    } catch (_: ReadOnlyCatalogException) {
                        notice = R.string.finance_failed_read_only
                    } catch (_: NotWritableException) {
                        notice = R.string.finance_failed_not_writable
                    } catch (_: Exception) {
                        // Dropped: its message may quote the notification.
                        notice = R.string.review_failed
                    }
                }
            } finally {
                tapping = false
            }
        }
    }

    /** Whether the editor that was opened for an item has saved it. */
    private suspend fun resolved(): Boolean {
        val handed = saved.get<String>(HANDED) ?: return false
        return try {
            (processing?.decision(handed) as? DecisionLookup.Found)?.state == DecisionState.DONE
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /** Noted before the editor opens, so that its save is seen also by a new process. */
    private fun handOver(checked: Checked) {
        if (checked.item == null) return
        saved[HANDED] = checked.event.id
        saved[SELECTED] = checked.event.id
    }

    fun create() {
        val shown = check as? CheckState.Ready ?: return
        if (reading || handedOff || shown.checked.evaluation.proposal == null) return
        drop()
        notice = null
        tapping = true
        run {
            try {
                val now = read()
                if (now == shown) {
                    proposalOf(shown.checked.event.id, shown.checked.evaluation)?.let {
                        handedOff = true
                        handOver(shown.checked)
                        showLinks(shown.checked)
                        token = proposals.offer(it)
                        offered = token
                    }
                } else {
                    check = now
                    // A failure is no new result.
                    if (now != CheckState.Failed) {
                        val tappable = (now as? CheckState.Ready)?.checked?.evaluation?.proposal != null
                        notice = if (tappable) R.string.rules_check_changed else R.string.rules_check_changed_only
                    }
                }
            } finally {
                tapping = false
            }
        }
    }

    /** The editor was navigated to. */
    fun opened() {
        token = null
    }

    /** Opening again reads them again; the catalog may stay as it was, which by itself shows nothing. */
    fun retryRules() = exclusive(R.string.finance_failed_retry) {
        finance.retry()
        kotlin.check(rules.state.value is RulesState.Ready)
        refresh()
    }

    fun retryEvent() = exclusive(R.string.rules_check_events_unavailable) {
        events.retry()
        kotlin.check(events.find(eventId) != EventLookup.Unavailable)
        refresh()
    }

    fun enterByHand() {
        drop()
        (check as? CheckState.Ready)?.let {
            handOver(it.checked)
            showLinks(it.checked)
        }
    }

    private fun showLinks(checked: Checked) {
        shownLinks = proposals.show(checked.event.id, checked.linked.mapTo(HashSet()) { it.id })
    }

    fun clearNotice() {
        notice = null
    }

    private fun withdraw() {
        offered?.let(proposals::clear)
        shownLinks?.let(proposals::clear)
    }

    private fun drop() {
        withdraw()
        token = null
        handedOff = false
    }

    private fun run(block: suspend () -> Unit) {
        job?.cancel()
        reading = true
        job = viewModelScope.launch {
            block()
            reading = false
        }
    }

    private suspend fun read(): CheckState = try {
        finance.open()
        rules.open()
        val catalog = finance.state.value as? FinanceState.Ready
        val stored = rules.state.value as? RulesState.Ready
        // Without the finance data nothing was noted that could be read.
        val noted = catalog?.let { processing?.decision(eventId) }
        val row = noted as? DecisionLookup.Found
        val waits = row?.state?.takeIf { it == DecisionState.TASK || it == DecisionState.UNCERTAIN }
        val alerts = if (waits == null) emptyList() else alerts(waits, row)
        val open = if (waits == null) emptySet() else openAlerts(eventId, waits, alerts)
        val readable = alerts.filter { it.eventId in open && it.event is EventLookup.Found }.map { it.eventId }
        val shown = saved.get<String>(SELECTED)?.takeIf { it in readable } ?: readable.lastOrNull() ?: eventId
        val found = events.find(shown)
        when {
            found !is EventLookup.Found -> {
                // The history of a deleted one has nothing left to decide, so its row goes.
                if (waits != null && found == EventLookup.Missing) processing?.sweep()
                CheckState.NoEvent(found, noted, if (found == EventLookup.Unreadable) open else emptySet())
            }
            catalog == null -> CheckState.Failed
            stored == null -> CheckState.NoRules
            else -> {
                val checked = checked(found.event.event, stored, catalog).copy(noted = noted)
                val item = waits?.let {
                    val counterparts = counterparts(it, row.decision, checked)
                    ItemView(it, row.decision, alerts, open, counterparts, picked(), shown)
                }
                CheckState.Ready(checked.copy(item = item))
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Dropped: its message may quote the notification.
        CheckState.Failed
    }

    /**
     * A task may have others of its post. An uncertain notification is its own item, shown with those of its
     * post that it may update, which are not acted on. Oldest first.
     */
    private suspend fun alerts(state: DecisionState, noted: DecisionLookup.Found): List<AlertView> {
        val source = checkNotNull(processing)
        val found = if (state == DecisionState.TASK) {
            source.item(eventId).alerts
        } else {
            noted.decision.related.map { Alert(it, source.decision(it), transactions.ofEvent(it)) } +
                Alert(eventId, noted, transactions.ofEvent(eventId))
        }
        val views = found.map { AlertView(it.eventId, it.decision, events.find(it.eventId), it.links) }
        // A task comes in the order of the history already; a deleted one has no place in it any more.
        if (state == DecisionState.TASK) return views
        return views.sortedBy { (it.event as? EventLookup.Found)?.event?.seq ?: Long.MIN_VALUE }
    }

    /** Searched anew each time: the transfer that the proposal of today may already be. */
    private suspend fun counterparts(state: DecisionState, noted: Decision, checked: Checked): Counterparts {
        val proposal = checked.evaluation.proposal?.takeIf { it.type == TransactionType.TRANSFER }
        return if (proposal == null) Counterparts() else checkNotNull(processing).counterparts(proposal)
    }

    private suspend fun picked(): TransactionEntry? {
        val id = saved.get<String>(PICKED) ?: return null
        return when (val found = transactions.find(TransactionId(id))) {
            is TransactionLookup.Found -> TransactionEntry.Readable(found.stored)
            TransactionLookup.Unreadable -> TransactionEntry.Unreadable(id, null)
            TransactionLookup.Missing -> null
        }
    }

    private suspend fun checked(event: CapturedEvent, stored: RulesState.Ready, ready: FinanceState.Ready): Checked {
        val linked = transactions.ofEvent(event.id)
        val lookupState = lookups.state.value
        val complete = ready.unreadable == 0
        val evaluation = evaluateSaved(event, stored, ready, lookupState, dispatcher)
        return Checked(event, stored, ready.catalog, complete, lookupState, linked, evaluation)
    }

    override fun onCleared() = withdraw()
}
