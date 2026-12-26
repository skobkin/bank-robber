package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.storage.Cursor
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionQuery
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.FinanceViewModel

private const val FILTER = "transactionFilter"
internal const val PAGE = 50

/** The chips of the list; a null [review] shows everything. */
enum class ListFilter(val review: Review?) {
    NEEDS_REVIEW(Review.NEEDS_REVIEW),
    DRAFTS(Review.DRAFT),
    APPROVED(Review.APPROVED),
    IGNORED(Review.IGNORED),
    ALL(null),
}

data class TransactionList(
    val filter: ListFilter,
    val entries: List<TransactionEntry>,
    val counts: Map<Review, Int>,
    /** Where to go on, null at the end. */
    val next: Cursor?,
    val loading: Boolean = false,
    val failed: Boolean = false,
)

internal val TransactionEntry.id: String
    get() = when (this) {
        is TransactionEntry.Readable -> stored.transaction.id.value
        is TransactionEntry.Unreadable -> id
    }

class TransactionListViewModel(
    finance: FinanceRepository,
    private val transactions: TransactionRepository,
    private val saved: SavedStateHandle,
) : FinanceViewModel(finance) {
    /** Null until it is known whether something waits for review. */
    var filter: ListFilter? by mutableStateOf(saved.get<String>(FILTER)?.let(ListFilter::valueOf))
        private set

    var list: TransactionList? by mutableStateOf(null)
        private set

    private val loads = Mutex()
    private var more: Job? = null

    /** The value of changes after the last failed load, which may have caused it itself. */
    private var failedAt: Long? = null

    init {
        viewModelScope.launch { transactions.changes.collect { if (it != failedAt) reload() } }
    }

    fun select(next: ListFilter) {
        if (next == filter) return
        remember(next)
        viewModelScope.launch { reload() }
    }

    fun refresh() {
        viewModelScope.launch { reload() }
    }

    fun loadMore() {
        if (more?.isActive == true) return
        more = viewModelScope.launch {
            loads.withLock {
                val shown = list?.takeIf { it.filter == filter } ?: return@withLock
                val from = shown.next ?: return@withLock
                list = try {
                    val (entries, next) = fetch(shown.filter, from, 1)
                    shown.copy(entries = (shown.entries + entries).distinctBy { it.id }, next = next, failed = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failedAt = transactions.changes.value
                    shown.copy(failed = true)
                }
            }
        }
    }

    private fun remember(next: ListFilter) {
        filter = next
        saved[FILTER] = next.name
    }

    /** From the top, as far as was shown before, so that the place in the list stays. */
    private suspend fun reload() = loads.withLock {
        try {
            val counts = transactions.counts()
            val current = filter
                ?: (if ((counts[Review.NEEDS_REVIEW] ?: 0) > 0) ListFilter.NEEDS_REVIEW else ListFilter.ALL)
                    .also(::remember)
            val shown = list?.takeIf { it.filter == current }
            if (shown == null) list = TransactionList(current, emptyList(), counts, null, loading = true)
            val (entries, next) = fetch(current, null, maxOf(shown?.entries?.size ?: 0, PAGE))
            list = TransactionList(current, entries, counts, next)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failedAt = transactions.changes.value
            list = list?.copy(loading = false, failed = true)
                ?: TransactionList(filter ?: ListFilter.ALL, emptyList(), emptyMap(), null, failed = true)
        }
    }

    /** At least [wanted] entries, or all up to the end: a page may hold fewer than asked for, even none. */
    private suspend fun fetch(filter: ListFilter, after: Cursor?, wanted: Int): Pair<List<TransactionEntry>, Cursor?> {
        val entries = mutableListOf<TransactionEntry>()
        var cursor = after
        do {
            val page = transactions.page(TransactionQuery(review = filter.review), cursor, PAGE)
            entries += page.entries
            cursor = page.next
        } while (cursor != null && entries.size < wanted)
        return entries.distinctBy { it.id } to cursor
    }
}
