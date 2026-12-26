package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.Cursor
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionQuery
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.institutions.EntityViewModel
import skobkin.bankrobber.ui.finance.institutions.Outcome
import kotlin.math.abs

private const val PICK_PAGE = 200

/** The entries that can be the other side of [base], and how many others there are. */
data class MergeCandidates(
    val base: Transaction,
    val entries: List<Transaction>,
    val leftOut: Int,
    /** There may be more to come. */
    val loading: Boolean,
)

/** Picks the other side of a transfer from an expense or income. */
class MergePickViewModel(
    finance: FinanceRepository,
    private val transactions: TransactionRepository,
    private val id: TransactionId,
) : EntityViewModel(finance) {
    var candidates: MergeCandidates? by mutableStateOf(null)
        private set

    var failed by mutableStateOf(false)
        private set

    /** The value of changes after the last failed load, which may have caused it itself. */
    private var failedAt: Long? = null

    init {
        viewModelScope.launch { transactions.changes.collectLatest { if (it != failedAt) load() } }
    }

    fun refresh() {
        viewModelScope.launch { load() }
    }

    /**
     * Reads everything, as the order is by nearness in time, which the storage has no pages for. A first
     * load shows what it has so far; a later one replaces the list when it is complete.
     */
    private suspend fun load() {
        try {
            val base = (transactions.find(id) as? TransactionLookup.Found)?.stored?.transaction
            val wanted = when (base?.type) {
                TransactionType.EXPENSE -> TransactionType.INCOME
                TransactionType.INCOME -> TransactionType.EXPENSE
                else -> null
            }
            // Gone, or no longer something that has another side: the screen below says what it is.
            if (base == null || wanted == null) return finish(Outcome.CLOSED)
            val first = candidates?.loading != false
            val found = mutableListOf<Transaction>()
            var others = 0
            var after: Cursor? = null
            do {
                val page = transactions.page(TransactionQuery(), after, PICK_PAGE)
                for (entry in page.entries) {
                    if (entry.id == id.value) continue
                    val other = (entry as? TransactionEntry.Readable)?.stored?.transaction
                    if (other != null && other.type == wanted && other.review != Review.IGNORED) {
                        found += other
                    } else {
                        others++
                    }
                }
                after = page.next
                if (first || after == null) {
                    val entries = nearestFirst(base, found.distinctBy { it.id })
                    candidates = MergeCandidates(base, entries, others, loading = after != null)
                }
            } while (after != null)
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failedAt = transactions.changes.value
            failed = true
        }
    }

    /** Undated ones last; of two equally near the newer one first. */
    private fun nearestFirst(base: Transaction, others: List<Transaction>): List<Transaction> {
        val at = base.sortKey.at
        return others.sortedWith(
            compareBy<Transaction> { it.occurrence == null }
                .thenBy { abs(it.sortKey.at - at) }
                .thenByDescending { it.sortKey.at },
        )
    }
}
