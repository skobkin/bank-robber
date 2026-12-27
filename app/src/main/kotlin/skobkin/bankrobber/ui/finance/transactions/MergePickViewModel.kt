package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

/** How far around the day of the entry the first read goes. */
private const val NEAR_DAYS = 3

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

    // Loads take turns, so that the first part of one never replaces the whole of another.
    private val turns = Mutex()

    /** The value of changes after the last failed load, which may have caused it itself. */
    private var failedAt: Long? = null

    init {
        viewModelScope.launch {
            transactions.changes.collectLatest { turns.withLock { if (it != failedAt) load() } }
        }
    }

    /** Tries again after a failure. A second tap finds nothing left to do once the first one has loaded. */
    fun refresh() {
        viewModelScope.launch { turns.withLock { if (failed) load() } }
    }

    /**
     * Reads everything, as the order is by nearness in time, which the storage has no pages for. The
     * entries of the days around [the entry][MergeCandidates.base] come first and are read first, so that
     * a first load can show them in their place while the rest is read.
     */
    private suspend fun load() {
        // A later load replaces the list only once it is complete.
        val show = candidates?.loading != false
        if (failed) {
            failed = false
            candidates = candidates?.copy(loading = true)
        }
        try {
            val base = (transactions.find(id) as? TransactionLookup.Found)?.stored?.transaction
            val wanted = when (base?.type) {
                TransactionType.EXPENSE -> TransactionType.INCOME
                TransactionType.INCOME -> TransactionType.EXPENSE
                else -> null
            }
            // Gone, or no longer something that has another side: the screen below says what it is.
            if (base == null || wanted == null) return finish(Outcome.CLOSED)
            fun fits(other: Transaction) =
                other.id != base.id && other.type == wanted && other.review != Review.IGNORED

            // Without a time there are no days around it.
            val days = base.occurrence?.let { it.localDay - NEAR_DAYS..it.localDay + NEAR_DAYS }
            fun near(other: Transaction) = days != null && other.occurrence != null && other.sortKey.day in days
            fun ordered(found: List<Transaction>): List<Transaction> {
                val (first, rest) = found.distinctBy { it.id }.partition(::near)
                return nearestFirst(base, first) + nearestFirst(base, rest)
            }

            if (show && days != null) {
                val found = mutableListOf<Transaction>()
                read(TransactionQuery(days = days)) { entries ->
                    found += entries.mapNotNull { it.readable() }.filter(::fits)
                }
                candidates = MergeCandidates(base, ordered(found), 0, loading = true)
            }
            val found = mutableListOf<Transaction>()
            var others = 0
            read(TransactionQuery()) { entries ->
                for (entry in entries) {
                    if (entry.id == id.value) continue
                    val other = entry.readable()
                    if (other != null && fits(other)) found += other else others++
                }
                // Without days around the entry there is nothing to show first, so it grows as it is read.
                if (show && days == null) candidates = MergeCandidates(base, ordered(found), others, loading = true)
            }
            candidates = MergeCandidates(base, ordered(found), others, loading = false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failedAt = transactions.changes.value
            failed = true
        } finally {
            // A complete list stays one, or the next load would cut it to the days around the entry.
            if (!show) candidates = candidates?.copy(loading = false)
        }
    }

    private suspend fun read(query: TransactionQuery, take: (List<TransactionEntry>) -> Unit) {
        var after: Cursor? = null
        do {
            val page = transactions.page(query, after, PICK_PAGE)
            take(page.entries)
            after = page.next
        } while (after != null)
    }

    private fun TransactionEntry.readable(): Transaction? = (this as? TransactionEntry.Readable)?.stored?.transaction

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
