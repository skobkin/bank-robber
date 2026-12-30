package skobkin.bankrobber.ui.finance.processing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.DecisionEntry
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.storage.ProcessingRepository

/** One thing to decide: a notification, or the updates of one. [eventIds] has the newest first. */
data class ReviewItem(val eventIds: List<String>, val reasons: List<String>, val unreadable: Boolean = false) {
    override fun toString(): String = "ReviewItem"
}

/**
 * The items of the task rows, given newest first. Rows are one item if they name each other or a common
 * earlier post.
 */
internal fun groupTasks(entries: List<DecisionEntry>): List<ReviewItem> {
    val parents = HashMap<String, String>()
    fun root(id: String): String {
        var at = id
        while (true) {
            val up = parents[at] ?: return at
            parents[up]?.let { parents[at] = it }
            at = up
        }
    }
    for (entry in entries) {
        for (related in (entry.decision as? DecisionLookup.Found)?.decision?.related.orEmpty()) {
            val (one, other) = root(entry.eventId) to root(related)
            if (one != other) parents[one] = other
        }
    }
    return entries.groupBy { root(it.eventId) }.values.map { rows ->
        ReviewItem(
            rows.map { it.eventId },
            rows.flatMap { (it.decision as? DecisionLookup.Found)?.decision?.reasons.orEmpty() }.distinct(),
            unreadable = rows.any { it.decision == DecisionLookup.Unreadable },
        )
    }
}

private const val TASKS_PAGE = 50

/** All that waits for a decision. The lock of the store is given back after every page. */
internal suspend fun reviewItems(
    processing: ProcessingRepository,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): List<ReviewItem> {
    val entries = mutableListOf<DecisionEntry>()
    var after: Long? = null
    do {
        val page = processing.page(DecisionState.TASK, after, TASKS_PAGE)
        entries += page.entries
        after = page.next
    } while (after != null)
    return withContext(dispatcher) { groupTasks(entries) }
}

/**
 * What the dashboard says is to review: the items and the transactions that need review. Null while that is
 * not known. Somebody without finance data is not given any by this.
 */
internal fun toReview(
    databaseExists: () -> Boolean,
    finance: FinanceRepository,
    transactions: TransactionRepository,
    processing: ProcessingRepository,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): Flow<Int?> = flow {
    if (finance.state.value !is FinanceState.Ready && !withContext(dispatcher) { databaseExists() }) {
        emit(0)
        return@flow
    }
    finance.open()
    // A state flow, so that changes that come while counting are counted once.
    emitAll(
        transactions.changes.map {
            try {
                (transactions.counts()[Review.NEEDS_REVIEW] ?: 0) + reviewItems(processing).size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        },
    )
}
