package skobkin.bankrobber.ui.detail

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionGoneException
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.ActionViewModel
import skobkin.bankrobber.ui.knownCount

private const val DRAFT = "commentDraft"

class EventDetailViewModel(
    val eventId: String,
    private val events: EventRepository,
    private val finance: FinanceRepository,
    private val transactions: TransactionRepository,
    private val saved: SavedStateHandle,
) : ActionViewModel() {
    /**
     * How many transactions are linked to this event, null while or if that is not known. Deleting
     * does not wait for it.
     */
    var linkedTransactions: Int? by mutableStateOf(null)
        private set

    /** The transactions this event is linked to, null while or if that is not known. */
    var links: List<TransactionEntry>? by mutableStateOf(null)
        private set

    var linksFailed by mutableStateOf(false)
        private set

    val financeState: StateFlow<FinanceState> = finance.state

    private var unlinking = false

    /** The value of changes after the last failed load, which may have caused it itself. */
    private var failedAt: Long? = null

    fun retryLinks() {
        // Shows the progress meanwhile, and no button to tap again.
        linksFailed = false
        viewModelScope.launch { loadLinks() }
    }

    /** True while the finance storage is opened again. Further taps are ignored until then. */
    var retrying by mutableStateOf(false)
        private set

    /**
     * Also opens the finance storage again, which the links need. Reports a problem that is still there
     * as a failure, so that the tap has a visible outcome.
     */
    fun retryFinance() {
        if (retrying) return
        retrying = true
        linksFailed = false
        action(R.string.finance_failed_retry) {
            try {
                finance.retry()
                loadLinks()
                val now = finance.state.value
                check(now is FinanceState.Ready && !now.readOnly)
            } finally {
                retrying = false
            }
        }
    }

    private suspend fun loadLinks() {
        try {
            links = transactions.ofEvent(eventId)
            linksFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failedAt = transactions.changes.value
            links = null
            linksFailed = true
        }
    }

    /** Both stay; only the link goes. */
    fun unlink(id: String) {
        if (unlinking) return
        unlinking = true
        action(R.string.transaction_failed_change) {
            try {
                transactions.unlink(TransactionId(id), eventId)
            } catch (_: TransactionGoneException) {
                error = R.string.transaction_gone
            } catch (_: NotWritableException) {
                error = R.string.finance_failed_not_writable
            } catch (_: ReadOnlyCatalogException) {
                error = R.string.finance_failed_read_only
            } finally {
                unlinking = false
            }
        }
    }

    init {
        viewModelScope.launch {
            try {
                finance.open()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not this screen's storage: the count stays unknown.
            }
        }
        viewModelScope.launch {
            transactions.changes.collect { if (it != failedAt) loadLinks() }
        }
        viewModelScope.launch {
            transactions.changes.collectLatest {
                linkedTransactions = null
                linkedTransactions = knownCount { transactions.linkCount(eventId) }
            }
        }
    }

    /**
     * Comment text being typed, null while untouched. It is put into saved state, because losing
     * typing on process recreation is worse than the system holding it in memory. That includes the
     * text of a stored comment while it is being edited. Captured content never goes there.
     */
    var draft: String? by mutableStateOf(saved.get<String>(DRAFT))
        private set

    /** True while a comment is on its way to storage, where it can no longer be held back. */
    var saving by mutableStateOf(false)
        private set

    var deleted by mutableStateOf(false)
        private set

    fun edit(text: String?) {
        draft = text
        saved[DRAFT] = text
    }

    fun save() {
        val text = draft ?: return
        saving = true
        action(R.string.failed_comment) {
            try {
                events.setComment(eventId, text.ifEmpty { null })
            } finally {
                saving = false
            }
        }
    }

    fun delete() = action(R.string.failed_delete) {
        events.delete(eventId)
        edit(null)
        deleted = true
    }
}
