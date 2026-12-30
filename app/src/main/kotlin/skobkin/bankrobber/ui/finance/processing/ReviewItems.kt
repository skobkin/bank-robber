package skobkin.bankrobber.ui.finance.processing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import skobkin.bankrobber.finance.rules.RuleId
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.DecisionEntry
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.rules.evaluateSaved
import skobkin.bankrobber.ui.finance.rules.report
import java.util.UUID
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.RulesState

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
    if (finance.state.value !is FinanceState.Ready) {
        if (!withContext(dispatcher) { databaseExists() }) {
            emit(0)
            return@flow
        }
        finance.open()
    }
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

/**
 * What a row of an item shows; [read] is what the rules make of the notification now, if anything, and
 * [missing] the names of what a transaction would still lack.
 */
data class ItemDetails(val event: EventLookup, val read: Transaction?, val missing: List<Int> = emptyList()) {
    override fun toString(): String = "ItemDetails"
}

/**
 * Where a transaction that was prepared by the processor came from: every notification it, or one merged into
 * it, was made from. The [defaults] are of its own preparation only, and say nothing of the values it has now.
 */
data class Origin(val defaults: List<Value>, val sources: List<EventLookup>) {
    override fun toString(): String = "Origin"
}

/** What the transaction screens ask of background processing. All of it only reads. */
class ReviewSources(
    private val processing: ProcessingRepository,
    private val events: EventRepository,
    private val finance: FinanceRepository,
    private val rules: RuleRepository,
    private val lookups: LookupSource,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    suspend fun items(): List<ReviewItem> = reviewItems(processing, dispatcher)

    suspend fun describe(eventId: String): ItemDetails {
        val found = events.find(eventId)
        rules.open()
        val catalog = finance.state.value as? FinanceState.Ready
        val stored = rules.state.value as? RulesState.Ready
        if (found !is EventLookup.Found || catalog == null || stored == null) return ItemDetails(found, null)
        val evaluation = evaluateSaved(found.event.event, stored, catalog, lookups.state.value, dispatcher)
        // No rule is being edited, and only the names of the values are asked for.
        val missing = report(evaluation, RuleId(UUID(0, 0).toString()), alone = false, emptyMap()).missing
        return ItemDetails(found, evaluation.proposal, missing)
    }

    /**
     * Null if no decision about one of [linked] says that it made [transaction]. The saved values are not
     * looked at again.
     */
    suspend fun origin(transaction: Transaction, linked: Set<String>): Origin? {
        val ids = (transaction.mergedFrom + transaction.id).map { it.value }
        val sources = mutableListOf<EventLookup>()
        var defaults = emptyList<Value>()
        for (eventId in linked) {
            val decision = (processing.decision(eventId) as? DecisionLookup.Found)?.decision ?: continue
            if (decision.transactionId !in ids) continue
            sources += events.find(eventId)
            if (decision.transactionId == transaction.id.value) {
                defaults = decision.defaults.mapNotNull { name -> Value.entries.find { it.name == name } }
            }
        }
        return if (sources.isEmpty()) null else Origin(defaults, sources)
    }
}
