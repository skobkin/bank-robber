package skobkin.bankrobber.ui.detail

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import skobkin.bankrobber.R
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.ActionViewModel
import skobkin.bankrobber.ui.finance.transactions.knownCount

private const val DRAFT = "commentDraft"

class EventDetailViewModel(
    val eventId: String,
    private val events: EventRepository,
    finance: FinanceRepository,
    transactions: TransactionRepository,
    private val saved: SavedStateHandle,
) : ActionViewModel() {
    /**
     * How many transactions are linked to this event, null while or if that is not known. Deleting
     * does not wait for it.
     */
    var linkedTransactions: Int? by mutableStateOf(null)
        private set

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
