package skobkin.bankrobber.ui.finance.transactions

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import skobkin.bankrobber.capture.FakeEvents
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.Associations
import skobkin.bankrobber.finance.transactions.Linked
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.checkSelections
import skobkin.bankrobber.finance.transactions.checked
import skobkin.bankrobber.finance.transactions.merged
import skobkin.bankrobber.finance.transactions.reviewAfter
import skobkin.bankrobber.storage.Cursor
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.EventTakenException
import skobkin.bankrobber.storage.MergeRequest
import skobkin.bankrobber.storage.RelationConflictException
import skobkin.bankrobber.storage.SelectionRefused
import skobkin.bankrobber.storage.StaleMergeException
import skobkin.bankrobber.storage.StaleRelationException
import skobkin.bankrobber.storage.StaleTransactionException
import skobkin.bankrobber.storage.StoredTransaction
import skobkin.bankrobber.storage.TransactionEdit
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.TransactionGoneException
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionPage
import skobkin.bankrobber.storage.TransactionQuery
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.storage.UnreadableRelationException

/** In memory, in the order of the list. Only what the screens use. */
class FakeTransactionRepository : TransactionRepository {
    private val mutableChanges = MutableStateFlow(0L)
    override val changes = mutableChanges.asStateFlow()

    val stored = mutableListOf<StoredTransaction>()
    val events = mutableMapOf<TransactionId, Set<String>>()
    val relations = mutableMapOf<TransactionId, Set<Relation>>()
    /** How many relations of an entry cannot be read. */
    val unreadableRelations = mutableMapOf<TransactionId, Int>()

    /** The most entries in one page, to have more pages than asked for. */
    var perPage = Int.MAX_VALUE

    /** How many pages come back empty before the first entry, as a search with a long scan does. */
    var emptyPages = 0
    /** Runs inside every page; like a step of the real scan, it is not cut short by cancelling. */
    var onPage: suspend (TransactionQuery) -> Unit = {}

    /** What every page says it could not read. */
    var skippedPerPage = 0
    val queries = mutableListOf<TransactionQuery>()
    var failure: Exception? = null
    var countsFailure: Exception? = null
    var changeFailure: Exception? = null

    /** As a key that fails on reads, when the store ends in another state and signals that. */
    var failingReads = 0
    /** Rows that are stored but cannot be read. */
    val unreadable = mutableSetOf<TransactionId>()

    var finds = 0
        private set

    private fun failRead() {
        if (failingReads == 0) return
        failingReads--
        changed()
        error("The record cannot be read")
    }

    /** While set, changes wait for it. */
    var gate: CompletableDeferred<Unit>? = null
    var countGate: CompletableDeferred<Unit>? = null
    var eventLinks = mutableMapOf<String, Int?>()

    var pages = 0
        private set
    val calls = mutableListOf<String>()

    fun add(vararg transactions: Transaction, revision: Long = 1) {
        stored += transactions.map { StoredTransaction(it, revision) }
        changed()
    }

    fun changed() {
        mutableChanges.value++
    }

    private fun sorted() = stored.sortedWith(
        compareByDescending<StoredTransaction> { it.transaction.sortKey.day }
            .thenByDescending { it.transaction.sortKey.at }
            .thenByDescending { it.transaction.id.value },
    )

    override suspend fun page(query: TransactionQuery, after: Cursor?, limit: Int): TransactionPage {
        pages++
        queries += query
        failRead()
        failure?.let { throw it }
        // Read before waiting, as what a step of a scan has seen.
        val all = sorted().filter { matches(it.transaction, query) }
        withContext(NonCancellable) { onPage(query) }
        if (emptyPages > 0 && after == null) return TransactionPage(emptyList(), Cursor.Place(0, 0, "start"))
        val start = (after as Cursor.Place?)?.id
        val from = if (start == null || start == "start") 0 else all.indexOfFirst { it.transaction.id.value == start } + 1
        val entries = all.drop(from).take(minOf(limit, perPage))
        val last = entries.lastOrNull()?.transaction
        val next = if (last != null && from + entries.size < all.size) {
            Cursor.Place(last.sortKey.day, last.sortKey.at, last.id.value)
        } else {
            null
        }
        return TransactionPage(entries.map(TransactionEntry::Readable), next, skippedPerPage)
    }

    private fun matches(transaction: Transaction, query: TransactionQuery): Boolean {
        val text = query.text.trim()
        val days = query.days
        return (query.review == null || transaction.review == query.review) &&
            (query.account == null || transaction.primary.accountId == query.account ||
                transaction.destination.accountId == query.account) &&
            (days == null || transaction.sortKey.day in days) &&
            (query.type == null || transaction.type == query.type) &&
            (query.settlement == null || transaction.settlement == query.settlement) &&
            (text.isEmpty() || listOfNotNull(transaction.merchant, transaction.description)
                .any { it.contains(text, ignoreCase = true) })
    }

    override suspend fun counts(): Map<Review, Int> {
        countsFailure?.let { throw it }
        failure?.let { throw it }
        return Review.entries.associateWith { review -> stored.count { it.transaction.review == review } }
    }

    override suspend fun find(id: TransactionId): TransactionLookup {
        finds++
        failRead()
        failure?.let { throw it }
        if (id in unreadable) return TransactionLookup.Unreadable
        val found = stored.find { it.transaction.id == id } ?: return TransactionLookup.Missing
        val damaged = unreadableRelations[id] ?: 0
        return TransactionLookup.Found(found, events[id].orEmpty(), relations[id].orEmpty(), damaged)
    }

    override suspend fun linkCount(eventId: String): Int? {
        countGate?.await()
        return eventLinks[eventId]
    }

    override suspend fun linkedEvents(): Int? = eventLinks.size

    override suspend fun review(id: TransactionId, base: Long, saveAs: SaveAs): StoredTransaction =
        change("review $saveAs $base", id, base) {
            it.copy(
                review = when (saveAs) {
                    SaveAs.APPROVED -> Review.APPROVED
                    SaveAs.IGNORED -> Review.IGNORED
                    else -> Review.NEEDS_REVIEW
                },
            )
        }

    override suspend fun settle(id: TransactionId, base: Long, settlement: Settlement): StoredTransaction =
        change("settle $settlement $base", id, base) { it.copy(settlement = settlement) }

    override suspend fun delete(id: TransactionId, base: Long) {
        calls += "delete $base"
        gate?.await()
        val index = check(id, base)
        stored.removeAt(index)
        changed()
    }

    private suspend fun change(
        call: String,
        id: TransactionId,
        base: Long,
        transform: (Transaction) -> Transaction,
    ): StoredTransaction {
        calls += call
        gate?.await()
        val index = check(id, base)
        val result = StoredTransaction(transform(stored[index].transaction), base + 1)
        stored[index] = result
        changed()
        return result
    }

    private fun check(id: TransactionId, base: Long): Int {
        changeFailure?.let { throw it }
        failure?.let { throw it }
        val index = stored.indexOfFirst { it.transaction.id == id }
        if (index < 0) throw TransactionGoneException(id)
        if (stored[index].revision != base) throw StaleTransactionException()
        return index
    }

    var listFailure: Exception? = null

    /** Links of an event to nothing: the check of saving counts them, no list has them. */
    val orphans = mutableMapOf<String, Set<String>>()

    /** Runs as the next list is read, as a change in the meantime. */
    var beforeList: () -> Unit = {}

    override suspend fun ofEvent(eventId: String): List<TransactionEntry> {
        beforeList().also { beforeList = {} }
        (listFailure ?: failure)?.let { throw it }
        return sorted().filter { eventId in events[it.transaction.id].orEmpty() }.map {
            val id = it.transaction.id
            if (id in unreadable) TransactionEntry.Unreadable(id.value, null) else TransactionEntry.Readable(it)
        }
    }

    /** What the rules of saving look at. */
    var catalog: () -> FinanceCatalog = { FinanceCatalog() }

    val saves = mutableListOf<TransactionEdit>()

    /** Thrown by the next save after it has stored the change, as a commit that cannot be verified. */
    var failureAfterSave: Exception? = null

    /** As the real one, with the rules of the domain. */
    override suspend fun save(edit: TransactionEdit): StoredTransaction {
        saves += edit
        gate?.await()
        changeFailure?.let { throw it }
        val id = edit.transaction.id
        val index = stored.indexOfFirst { it.transaction.id == id }
        if (edit.base == null) {
            if (index >= 0) throw StaleTransactionException()
        } else {
            if (index < 0) throw TransactionGoneException(id)
            if (stored[index].revision != edit.base) throw StaleTransactionException()
        }
        val old = stored.getOrNull(index)?.transaction
        if (old == null) {
            for ((eventId, confirmed) in edit.evidence) {
                val links = stored.map { it.transaction.id }.filter { eventId in events[it].orEmpty() }
                    .mapTo(HashSet()) { it.value } + orphans[eventId].orEmpty()
                if (links.isNotEmpty() && links != confirmed) throw EventTakenException(eventId, links)
            }
        }
        val next = checked(
            edit.transaction.copy(createdAt = old?.createdAt ?: 5_000, editedAt = 6_000),
            catalog(),
        )
        val problems = checkSelections(next, old?.let { Associations.of(it) } ?: Associations.of(), catalog())
        if (problems.isNotEmpty()) throw SelectionRefused(problems)
        val record = next.copy(review = reviewAfter(old, next, edit.saveAs, catalog()))
        val result = StoredTransaction(record, (edit.base ?: 0) + 1)
        if (index >= 0) stored[index] = result else stored += result
        events[id] = events[id].orEmpty() + edit.evidence.map { it.eventId }
        changed()
        failureAfterSave?.let {
            failureAfterSave = null
            throw it
        }
        return result
    }

    override suspend fun link(id: TransactionId, eventId: String) {
        calls += "link $eventId"
        changeFailure?.let { throw it }
        if (stored.none { it.transaction.id == id }) throw TransactionGoneException(id)
        events[id] = events[id].orEmpty() + eventId
        changed()
    }

    override suspend fun unlink(id: TransactionId, eventId: String) {
        calls += "unlink $eventId"
        gate?.await()
        changeFailure?.let { throw it }
        if (stored.none { it.transaction.id == id }) throw TransactionGoneException(id)
        events[id] = events[id].orEmpty() - eventId
        changed()
    }

    override suspend fun relate(relation: Relation) {
        calls += "relate ${relation.kind}"
        requireBoth(relation)
        val existing = relations[relation.from].orEmpty().find { setOf(it.from, it.to) == setOf(relation.from, relation.to) }
        if (existing != null && existing != relation) throw RelationConflictException(existing)
        put(relation)
    }

    override suspend fun unrelate(relation: Relation) {
        calls += "unrelate ${relation.kind}"
        requireBoth(relation)
        remove(relation)
    }

    override suspend fun replaceRelation(existing: Relation, replacement: Relation) {
        calls += "replace ${existing.kind} ${replacement.kind}"
        requireBoth(existing)
        if (existing !in relations[existing.from].orEmpty()) throw StaleRelationException()
        remove(existing)
        put(replacement)
    }

    private fun requireBoth(relation: Relation) {
        changeFailure?.let { throw it }
        for (id in listOf(relation.from, relation.to)) {
            if (stored.none { it.transaction.id == id }) throw TransactionGoneException(id)
        }
    }

    private fun put(relation: Relation) {
        for (id in listOf(relation.from, relation.to)) relations[id] = relations[id].orEmpty() + relation
        changed()
    }

    private fun remove(relation: Relation) {
        for (id in listOf(relation.from, relation.to)) relations[id] = relations[id].orEmpty() - relation
        changed()
    }

    val merges = mutableListOf<MergeRequest>()

    /** Thrown by the next merge before it stores anything. */
    var mergeFailure: Exception? = null

    /** As the real one: it compares the basis and applies the rules of the domain. */
    override suspend fun merge(request: MergeRequest): StoredTransaction {
        merges += request
        gate?.await()
        mergeFailure?.let {
            mergeFailure = null
            throw it
        }
        val sources = listOf(request.survivor, request.absorbed)
        for ((id) in sources) if (stored.none { it.transaction.id == id }) throw TransactionGoneException(id)
        if (sources.any { (unreadableRelations[it.id] ?: 0) > 0 }) throw UnreadableRelationException()
        val (survivor, absorbed) = sources.map { source ->
            val id = source.id
            val record = stored.first { it.transaction.id == id }
            if (record.revision != source.revision || events[id].orEmpty() != source.events ||
                relations[id].orEmpty() != source.relations
            ) {
                throw StaleMergeException()
            }
            Linked(record.transaction, source.events, source.relations)
        }
        val result = merged(survivor, absorbed, request.choices, 6_000)
        val kept = survivor.transaction
        val saveAs = if (request.approve) SaveAs.APPROVED else SaveAs.NEEDS_REVIEW
        val record = result.transaction.copy(review = reviewAfter(kept, result.transaction, saveAs, catalog()))
        val next = StoredTransaction(record, request.survivor.revision + 1)
        stored.removeAll { it.transaction.id == absorbed.transaction.id }
        stored[stored.indexOfFirst { it.transaction.id == kept.id }] = next
        events[kept.id] = result.events
        events.remove(absorbed.transaction.id)
        relations[kept.id] = result.relations
        relations.remove(absorbed.transaction.id)
        changed()
        failureAfterSave?.let {
            failureAfterSave = null
            throw it
        }
        return next
    }
}

class FakeEventLookups : EventRepository by FakeEvents() {
    val lookups = mutableMapOf<String, EventLookup>()
    val deleted = mutableListOf<String>()

    /** While set, [find] answers only after it, with what was there before. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun find(eventId: String): EventLookup {
        val found = lookups[eventId] ?: EventLookup.Missing
        gate?.await()
        return found
    }

    override suspend fun delete(eventId: String) {
        deleted += eventId
    }
}
