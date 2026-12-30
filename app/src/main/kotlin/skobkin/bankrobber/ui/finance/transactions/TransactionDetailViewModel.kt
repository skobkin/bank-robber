package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionRefused
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.storage.StaleTransactionException
import skobkin.bankrobber.storage.StoredTransaction
import skobkin.bankrobber.storage.TransactionGoneException
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.storage.UnreadableTransactionException
import skobkin.bankrobber.ui.finance.institutions.EntityViewModel
import skobkin.bankrobber.ui.finance.institutions.Outcome
import skobkin.bankrobber.ui.finance.processing.Origin
import skobkin.bankrobber.ui.finance.processing.ReviewSources

/** A linked notification, or why there is none to show. */
data class Evidence(val eventId: String, val lookup: EventLookup) {
    override fun toString(): String = "Evidence"
}

/** What became of the notifications with [ids]: oldest first, and those that cannot be shown after them. */
internal suspend fun EventRepository.evidenceOf(ids: Collection<String>): List<Evidence> = ids.sorted()
    .map { Evidence(it, find(it)) }
    .sortedBy { (it.lookup as? EventLookup.Found)?.event?.event?.capturedAt ?: Long.MAX_VALUE }

/** A relation with the transaction at its other end, which is null if it cannot be read. */
data class Related(val relation: Relation, val other: Transaction?)

sealed interface TransactionDetail {
    data object Loading : TransactionDetail

    data object Failed : TransactionDetail

    data object Gone : TransactionDetail

    data object Unreadable : TransactionDetail

    data class Found(
        val stored: StoredTransaction,
        val evidence: List<Evidence>,
        val relations: List<Related>,
        val unreadableRelations: Int,
        /** Set if background processing prepared it. */
        val origin: Origin? = null,
    ) : TransactionDetail
}

class TransactionDetailViewModel(
    finance: FinanceRepository,
    private val transactions: TransactionRepository,
    private val events: EventRepository,
    private val id: TransactionId,
    private val review: ReviewSources? = null,
) : EntityViewModel(finance) {
    var detail: TransactionDetail by mutableStateOf(TransactionDetail.Loading)
        private set

    // Loads and changes take turns, so that an older answer never replaces a newer one.
    private val turns = Mutex()

    /** The value of changes after the last failed load, which may have caused it itself. */
    private var failedAt: Long? = null

    init {
        viewModelScope.launch {
            transactions.changes.collect { turns.withLock { if (it != failedAt) load() } }
        }
    }

    /** Also for what [changes][TransactionRepository.changes] says nothing about: a deleted notification. */
    fun refresh() {
        viewModelScope.launch { turns.withLock { load() } }
    }

    fun approve(revision: Long) = act { transactions.review(id, revision, SaveAs.APPROVED) }

    /** Sends to review, returns there or restores an ignored entry. */
    fun review(revision: Long) = act { transactions.review(id, revision, SaveAs.NEEDS_REVIEW) }

    fun ignore(revision: Long) = act { transactions.review(id, revision, SaveAs.IGNORED) }

    fun settle(revision: Long, settlement: Settlement) = act { transactions.settle(id, revision, settlement) }

    fun unrelate(relation: Relation) = act { transactions.unrelate(relation) }

    fun unlink(eventId: String) = act { transactions.unlink(id, eventId) }

    fun delete(revision: Long) = act {
        transactions.delete(id, revision)
        finish(Outcome.CLOSED)
    }

    /** Leaves the screen of an entry that is gone. */
    fun close() = finish(Outcome.CLOSED)

    /** Ignored while another action runs, however often it is asked for. */
    private fun act(block: suspend () -> Unit) {
        if (ending || detail !is TransactionDetail.Found) return
        exclusive(R.string.transaction_failed_change) {
            turns.withLock {
                try {
                    block()
                } catch (_: StaleTransactionException) {
                    error = R.string.transaction_changed
                } catch (e: TransactionGoneException) {
                    // The reload says so if it is the shown one, which then closes.
                    if (e.id != id) error = R.string.transaction_other_gone
                } catch (_: UnreadableTransactionException) {
                    // The reload says so.
                } catch (_: TransactionRefused) {
                    error = R.string.transaction_not_approvable
                } catch (_: NotWritableException) {
                    error = R.string.finance_failed_not_writable
                } catch (_: ReadOnlyCatalogException) {
                    error = R.string.finance_failed_read_only
                }
                load()
            }
        }
    }

    private suspend fun load() {
        if (ending) return
        detail = try {
            when (val found = transactions.find(id)) {
                is TransactionLookup.Found -> TransactionDetail.Found(
                    found.stored,
                    events.evidenceOf(found.events),
                    found.relations.mapNotNull { related(it) }.sortedBy { it.relation.kind },
                    found.unreadableRelations,
                    origin(found),
                )
                TransactionLookup.Missing -> TransactionDetail.Gone
                TransactionLookup.Unreadable -> TransactionDetail.Unreadable
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failedAt = transactions.changes.value
            TransactionDetail.Failed
        }
    }

    /** A decision that cannot be asked about takes nothing from the transaction, which is shown anyway. */
    private suspend fun origin(found: TransactionLookup.Found): Origin? = try {
        review?.origin(found.stored.transaction, found.events)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun related(relation: Relation): Related? {
        val other = if (relation.from == id) relation.to else relation.from
        return when (val found = transactions.find(other)) {
            is TransactionLookup.Found -> Related(relation, found.stored.transaction)
            TransactionLookup.Unreadable -> Related(relation, null)
            TransactionLookup.Missing -> null
        }
    }
}
