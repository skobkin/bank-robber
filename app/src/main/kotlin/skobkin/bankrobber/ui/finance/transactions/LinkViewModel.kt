package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.storage.TransactionGoneException
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.institutions.EntityViewModel
import skobkin.bankrobber.ui.finance.institutions.Outcome

/** The side of a link that is there already; the other one is being picked. */
sealed interface LinkTarget {
    data class Event(val eventId: String) : LinkTarget
    data class Entry(val id: TransactionId) : LinkTarget
}

/** Links one more notification and transaction, as picked from a list. */
class LinkViewModel(
    finance: FinanceRepository,
    private val transactions: TransactionRepository,
    private val target: LinkTarget,
) : EntityViewModel(finance) {
    /** The IDs on the picked side that are linked already. */
    var marked: Set<String> by mutableStateOf(emptySet())
        private set

    /** The value of changes after the last failed load, which may have caused it itself. */
    private var failedAt: Long? = null

    init {
        viewModelScope.launch { transactions.changes.collect { if (it != failedAt) load() } }
    }

    private suspend fun load() {
        try {
            marked = when (target) {
                is LinkTarget.Event -> transactions.ofEvent(target.eventId).map { it.id }.toSet()
                is LinkTarget.Entry ->
                    (transactions.find(target.id) as? TransactionLookup.Found)?.events.orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failedAt = transactions.changes.value
            error = R.string.transactions_failed_load
        }
    }

    fun link(picked: String) {
        if (ending || picked in marked) return
        exclusive(R.string.transaction_failed_change) {
            try {
                when (target) {
                    is LinkTarget.Event -> transactions.link(TransactionId(picked), target.eventId)
                    is LinkTarget.Entry -> transactions.link(target.id, picked)
                }
                finish(Outcome.SAVED)
            } catch (_: TransactionGoneException) {
                error = R.string.transaction_gone
            } catch (_: NotWritableException) {
                error = R.string.finance_failed_not_writable
            } catch (_: ReadOnlyCatalogException) {
                error = R.string.finance_failed_read_only
            }
        }
    }
}
