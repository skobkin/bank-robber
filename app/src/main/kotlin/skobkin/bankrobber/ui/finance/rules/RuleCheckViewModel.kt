package skobkin.bankrobber.ui.finance.rules

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.RulesState
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.FinanceViewModel
import skobkin.bankrobber.ui.finance.transactions.Proposals
import skobkin.bankrobber.ui.finance.transactions.id
import skobkin.bankrobber.ui.finance.transactions.proposalOf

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
) {
    override fun toString(): String = "Checked"
}

sealed interface CheckState {
    data object Loading : CheckState

    /** Something could not be read. */
    data object Failed : CheckState

    /** The notification is gone or cannot be read, as [lookup] says. */
    data class NoEvent(val lookup: EventLookup) : CheckState

    data object NoRules : CheckState

    data class Ready(val checked: Checked) : CheckState
}

/**
 * The check of one recorded notification with the saved rules. It writes nothing. A tap that uses the
 * result reads everything again first, and hands it over only if nothing of what is shown has changed.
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
        run { check = read() }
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
                    proposalOf(eventId, shown.checked.evaluation)?.let {
                        handedOff = true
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
        (check as? CheckState.Ready)?.let { showLinks(it.checked) }
    }

    private fun showLinks(checked: Checked) {
        shownLinks = proposals.show(eventId, checked.linked.mapTo(HashSet()) { it.id })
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
        val found = events.find(eventId)
        finance.open()
        rules.open()
        val catalog = finance.state.value as? FinanceState.Ready
        val stored = rules.state.value as? RulesState.Ready
        when {
            found !is EventLookup.Found -> CheckState.NoEvent(found)
            catalog == null -> CheckState.Failed
            stored == null -> CheckState.NoRules
            else -> CheckState.Ready(checked(found.event.event, stored, catalog))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Dropped: its message may quote the notification.
        CheckState.Failed
    }

    private suspend fun checked(event: CapturedEvent, stored: RulesState.Ready, ready: FinanceState.Ready): Checked {
        val linked = transactions.ofEvent(eventId)
        val lookupState = lookups.state.value
        val complete = ready.unreadable == 0
        val evaluation = withContext(dispatcher) {
            val running = currentCoroutineContext()
            val compiled = CompiledRules.of(stored.rules.map { it.rule }, stored.unreadable.map { it.institutionId })
            evaluate(event, compiled, ready.catalog, complete, lookupState) { running.ensureActive() }
        }
        return Checked(event, stored, ready.catalog, complete, lookupState, linked, evaluation)
    }

    override fun onCleared() = withdraw()
}
