package skobkin.bankrobber.ui.finance.processing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import skobkin.bankrobber.R
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.DecisionEntry
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.ui.finance.FinanceViewModel

private const val PAGE = 50

/** A decision with its notification, as far as both can be read. */
class NotificationRow(val eventId: String, val decision: DecisionLookup, val event: EventLookup) {
    override fun toString(): String = "NotificationRow($eventId)"
}

/** The notifications with decisions in [shown], newest first. */
class NotificationListViewModel(
    finance: FinanceRepository,
    private val processing: ProcessingRepository,
    private val events: EventRepository,
    changes: StateFlow<Long>,
    val shown: DecisionState,
) : FinanceViewModel(finance) {
    val processingState = processing.state

    /** Null until the first load. */
    var rows: List<NotificationRow>? by mutableStateOf(null)
        private set

    var more by mutableStateOf(false)
        private set

    var failed by mutableStateOf(false)
        private set

    private var wanted = PAGE
    private val requests = MutableStateFlow(0)

    init {
        action(R.string.processing_failed_open) { processing.open() }
        viewModelScope.launch {
            // One load at a time; what arrives during it is read once after it.
            combine(changes, requests) { _, _ -> }.conflate().collect { load() }
        }
    }

    /** Also reads the notifications again, which may have been deleted meanwhile. */
    fun refresh() {
        requests.value++
    }

    fun showMore() {
        wanted += PAGE
        refresh()
    }

    private suspend fun load() {
        try {
            val entries = mutableListOf<DecisionEntry>()
            var after: Long? = null
            do {
                val page = processing.page(shown, after, PAGE)
                entries += page.entries
                after = page.next
            } while (after != null && entries.size < wanted)
            rows = entries.map { NotificationRow(it.eventId, it.decision, events.find(it.eventId)) }
            more = after != null
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    /** Tries all problems once more. This also continues what waits. */
    fun tryAgain() = exclusive(R.string.processing_failed_action) {
        if (!processing.retryUnreadable()) error = R.string.processing_history_unreadable
        processing.processPending()
    }

    fun markHandled(row: NotificationRow) = exclusive(R.string.processing_failed_action) {
        // The question was about what was shown, which another write may have replaced.
        if (!processing.decision(row.eventId).isStill(row.decision)) {
            error = R.string.processing_row_changed
            refresh()
            return@exclusive
        }
        // Only what cannot be read is marked; anything else is dismissed.
        val unreadable = row.decision == DecisionLookup.Unreadable ||
            problemCause(row.decision) == ProblemCause.UnreadableEvent
        if (unreadable) processing.markHandled(row.eventId) else processing.dismiss(setOf(row.eventId))
    }

    /** The unreadable events that have no row. */
    fun markHandledWithoutId() = exclusive(R.string.processing_failed_action) { processing.markHandled(null) }

    fun leave(eventId: String) = exclusive(R.string.processing_failed_action) {
        processing.leaveWaiting(setOf(eventId))
    }
}

private fun DecisionLookup.isStill(shown: DecisionLookup): Boolean =
    if (this is DecisionLookup.Found && shown is DecisionLookup.Found) {
        state == shown.state && revision == shown.revision
    } else {
        this == shown
    }
