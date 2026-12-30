package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionLimits
import skobkin.bankrobber.storage.Cursor
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionQuery
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.FinanceViewModel
import skobkin.bankrobber.ui.finance.lineInput
import skobkin.bankrobber.ui.finance.processing.ItemDetails
import skobkin.bankrobber.ui.finance.processing.Origin
import skobkin.bankrobber.ui.finance.processing.ReviewItem
import skobkin.bankrobber.ui.finance.processing.ReviewSources

private const val FILTER = "transactionFilter"
internal const val PAGE = 50

/** How long typing has to stop before the search runs. */
internal const val SEARCH_PAUSE = 300L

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
    /** What the entries are those of: the chip together with the search. */
    val query: TransactionQuery,
    val entries: List<TransactionEntry>,
    val counts: Map<Review, Int>,
    /** Where to go on, null at the end. */
    val next: Cursor?,
    /** More is being read; [entries] grow as it goes. */
    val loading: Boolean = false,
    /** Rows that the search could not look into, as far as it has got. */
    val skipped: Int = 0,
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
    defaultFilter: ListFilter? = null,
    /** Set for the list that also shows the items to decide, and where its transactions came from. */
    private val review: ReviewSources? = null,
) : FinanceViewModel(finance) {
    /** Null until it is known whether something waits for review. */
    var filter: ListFilter? by mutableStateOf(saved.get<String>(FILTER)?.let(ListFilter::valueOf) ?: defaultFilter)
        private set

    var search: ListSearch by mutableStateOf(ListSearch.restore(saved))
        private set

    var list: TransactionList? by mutableStateOf(null)
        private set

    /** What waits for a decision; null until it was read. */
    var items: List<ReviewItem>? by mutableStateOf(null)
        private set

    var itemsFailed: Boolean by mutableStateOf(false)
        private set

    /** Of the item rows that were in view. */
    val details = mutableStateMapOf<String, ItemDetails>()

    /** Of the transaction rows that were in view; null for one that was not prepared. */
    val origins = mutableStateMapOf<String, Origin?>()

    /** The last seen changes, so that the rows in view ask for their details again. */
    var version: Long by mutableLongStateOf(0)
        private set

    private val itemLoads = Mutex()

    /** The last load failed, whichever call of it did. */
    var failed by mutableStateOf(false)
        private set

    /** What belongs to the selected chip and the search. */
    val shown: TransactionList?
        get() = list?.takeIf { it.filter == filter && it.query == search.query(it.filter.review) }

    private val loads = Mutex()

    /** The parent of every load, so that a newer chip or search can cancel what is running. */
    private val scans =
        CoroutineScope(viewModelScope.coroutineContext + Job(viewModelScope.coroutineContext.job))
    private var more: Job? = null
    private var retry: Job? = null

    /** The value of changes after the last failed load, which may have caused it itself. */
    private var failedAt: Long? = null

    init {
        if (review != null) {
            viewModelScope.launch {
                // Only changes read the items again, never the search or a chip.
                transactions.changes.collect {
                    version = it
                    loadItems()
                }
            }
        }
        viewModelScope.launch {
            transactions.changes.collect { signal ->
                // Waited for, so that what arrives during a long search is read once after it.
                scans.launch { loads.withLock { if (signal != failedAt) reload() } }.join()
            }
        }
    }

    fun select(next: ListFilter) {
        if (next == filter) return
        remember(next)
        restart()
    }

    fun search(changed: ListSearch) {
        val before = search
        val next = changed.copy(text = lineInput(changed.text, before.text, TransactionLimits.DESCRIPTION))
        if (next == before) return
        search = next
        next.save(saved)
        val review = filter?.review
        if (next.query(review) == before.query(review)) return
        restart(if (next.text != before.text && next.text.isNotBlank()) SEARCH_PAUSE else 0)
    }

    fun describe(eventId: String) {
        val sources = review ?: return
        viewModelScope.launch {
            try {
                details[eventId] = sources.describe(eventId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                details[eventId] = ItemDetails(EventLookup.Unavailable, null)
            }
        }
    }

    fun origin(transactionId: String) {
        val sources = review ?: return
        if (!isUuid(transactionId)) return
        viewModelScope.launch {
            try {
                val found = transactions.find(TransactionId(transactionId)) as? TransactionLookup.Found
                origins[transactionId] = found?.let { sources.origin(it.stored.transaction, it.events) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The row says nothing of its origin then; the transaction itself is shown.
                origins.remove(transactionId)
            }
        }
    }

    private suspend fun loadItems(): Unit = itemLoads.withLock {
        try {
            items = review?.items()
            itemsFailed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            itemsFailed = true
        }
    }

    fun refresh() {
        if (review != null) viewModelScope.launch { loadItems() }
        if (retry?.isActive == true) return
        retry = scans.launch { loads.withLock { reload() } }
    }

    fun loadMore() {
        if (more?.isActive == true) return
        more = scans.launch {
            loads.withLock {
                // A list that could not be brought up to date does not grow; Retry reads it again.
                if (failed) return@withLock
                val current = shown ?: return@withLock
                val from = current.next ?: return@withLock
                try {
                    fetch(current.query, from, 1) { entries, next, skipped, done ->
                        list = current.copy(
                            entries = (current.entries + entries).distinctBy { it.id },
                            next = next,
                            loading = !done,
                            skipped = current.skipped + skipped,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    fail()
                }
            }
        }
    }

    private fun restart(pause: Long = 0) {
        scans.coroutineContext.cancelChildren()
        more = null
        failed = false
        scans.launch {
            delay(pause)
            loads.withLock { reload() }
        }
    }

    private fun remember(next: ListFilter) {
        filter = next
        saved[FILTER] = next.name
    }

    private suspend fun firstFilter(counts: Map<Review, Int>): ListFilter {
        if ((counts[Review.NEEDS_REVIEW] ?: 0) > 0) return ListFilter.NEEDS_REVIEW.also(::remember)
        if (items == null) loadItems()
        // Where the failure is said, but not kept: the next time it is asked again.
        if (itemsFailed) return ListFilter.NEEDS_REVIEW.also { filter = it }
        return (if (items.isNullOrEmpty()) ListFilter.ALL else ListFilter.NEEDS_REVIEW).also(::remember)
    }

    /**
     * From the top, as far as was shown before, so that the place in the list stays. With nothing to
     * keep in place, what is found is shown as it comes.
     */
    private suspend fun reload() {
        // A retry shows that it runs, and what is shown stays.
        if (failed) {
            failed = false
            list = list?.copy(loading = true)
        }
        try {
            val counts = transactions.counts()
            val current = filter ?: firstFilter(counts)
            val query = search.query(current.review)
            val before = list?.takeIf { it.filter == current && it.query == query }
            val asItComes = before?.entries.isNullOrEmpty()
            currentCoroutineContext().ensureActive()
            if (asItComes) list = TransactionList(current, query, emptyList(), counts, null, loading = true)
            fetch(query, null, maxOf(before?.entries?.size ?: 0, PAGE)) { entries, next, skipped, done ->
                if (asItComes || done) {
                    list = TransactionList(current, query, entries, counts, next, loading = !done, skipped = skipped)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            fail()
        }
    }

    /** Not said of a load that a newer chip or search has replaced meanwhile. */
    private suspend fun fail() {
        failedAt = transactions.changes.value
        currentCoroutineContext().ensureActive()
        list = list?.copy(loading = false)
        failed = true
    }

    /**
     * Reads at least [wanted] entries, or all up to the end: a page may hold fewer than asked for, even
     * none. After every page, [found] gets everything read so far.
     */
    private suspend fun fetch(
        query: TransactionQuery,
        after: Cursor?,
        wanted: Int,
        found: (entries: List<TransactionEntry>, next: Cursor?, skipped: Int, done: Boolean) -> Unit,
    ) {
        val entries = LinkedHashMap<String, TransactionEntry>()
        var cursor = after
        var skipped = 0
        do {
            val page = transactions.page(query, cursor, PAGE)
            // A page that was being read when this was cancelled is not shown any more.
            currentCoroutineContext().ensureActive()
            page.entries.forEach { entries.putIfAbsent(it.id, it) }
            cursor = page.next
            skipped += page.skipped
            val done = cursor == null || entries.size >= wanted
            found(entries.values.toList(), cursor, skipped, done)
        } while (!done)
    }
}
