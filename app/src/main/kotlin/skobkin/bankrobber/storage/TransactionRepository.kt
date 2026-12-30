package skobkin.bankrobber.storage

import kotlinx.coroutines.flow.StateFlow
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.transactions.MergeChoices
import skobkin.bankrobber.finance.transactions.Relation
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.SelectionProblem
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SortKey
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionType

/** [revision] rises with every saved change; a change is only accepted on top of the latest one. */
data class StoredTransaction(val transaction: Transaction, val revision: Long)

/** Null and an empty [text] filter nothing out. */
data class TransactionQuery(
    val review: Review? = null,
    /** Either side. */
    val account: AccountId? = null,
    /** Recorded local days as epoch days. Leaves out undated transactions. */
    val days: ClosedRange<Long>? = null,
    val type: TransactionType? = null,
    val settlement: Settlement? = null,
    /** Looked for in the merchant and the description, ignoring case and surrounding blanks. */
    val text: String = "",
) {
    override fun toString(): String = "TransactionQuery"
}

/** Where a page ended: its last row. */
sealed interface Cursor {
    /** The place of the row in the order of the list. */
    data class Place(val day: Long, val at: Long, val id: String) : Cursor

    /** A row without a sound place. These come after all others, by row number. */
    data class DamagedRow(val rowId: Long) : Cursor
}

sealed interface TransactionEntry {
    data class Readable(val stored: StoredTransaction) : TransactionEntry

    /** The row cannot be read. It is kept, cannot be edited and still protects what it uses. */
    data class Unreadable(
        /** Not a UUID where the stored ID cannot be read; still its own in every list. */
        val id: String,
        /** Null where the stored day, time or ID is damaged. */
        val key: SortKey?,
    ) : TransactionEntry
}

/**
 * Newest first, undated ones on top, those without a sound place last. There may be fewer entries than
 * asked for, even none, before the end: only a null [next] says that there is nothing more. [skipped]
 * counts the rows that were left out because they cannot be read, so that a filter on what is encrypted
 * cannot tell whether they match.
 */
data class TransactionPage(val entries: List<TransactionEntry>, val next: Cursor?, val skipped: Int = 0)

sealed interface TransactionLookup {
    data class Found(
        val stored: StoredTransaction,
        val events: Set<String>,
        val relations: Set<Relation>,
        /** Relations of it that are stored but cannot be read, and so are not among [relations]. */
        val unreadableRelations: Int,
    ) : TransactionLookup

    data object Missing : TransactionLookup

    data object Unreadable : TransactionLookup
}

/**
 * [transaction] as it shall be stored. The store decides creation and edit time, what was merged into
 * it and the review state, so those of [transaction] are not looked at.
 */
data class TransactionEdit(
    val transaction: Transaction,
    /** The revision the edit started from, null for a new transaction. */
    val base: Long?,
    val saveAs: SaveAs,
    /** The notifications to link, at most one entry for each. */
    val evidence: Set<NewEvidence> = emptySet(),
    /** Each has to involve [transaction]. */
    val addRelations: Set<Relation> = emptySet(),
)

/** [confirmedLinks]: the transactions of this event that the owner saw and accepted beside a new one. */
data class NewEvidence(val eventId: String, val confirmedLinks: Set<String>) {
    override fun toString(): String = "NewEvidence"
}

/** One side of a merge as the preview showed it. */
data class MergeSource(
    val id: TransactionId,
    val revision: Long,
    val events: Set<String>,
    val relations: Set<Relation>,
)

/** [survivor] is the transaction the merge was started from, and keeps its ID. */
data class MergeRequest(
    val survivor: MergeSource,
    val absorbed: MergeSource,
    val choices: MergeChoices,
    val approve: Boolean,
)

/** The transaction was saved by somebody else in the meantime, or exists already. */
class StaleTransactionException : IllegalStateException("The transaction was changed")

/** [id] is the one that is gone, of the two where a call involves two. */
class TransactionGoneException(val id: TransactionId) : IllegalStateException("The transaction does not exist")

/** A transaction, its evidence or its relations changed since the merge was previewed. */
class StaleMergeException : IllegalStateException("A transaction to be merged was changed")

/** The relation that was to be replaced is not there any more in the form that was shown. */
class StaleRelationException : IllegalStateException("The relation was changed")

/**
 * A new transaction would stand unnoticed beside others: [links] are all that [eventId] has, under stand-ins
 * where an ID cannot be read.
 */
class EventTakenException(val eventId: String, val links: Set<String>) :
    IllegalStateException("The notification has a transaction")

class UnreadableTransactionException : IllegalStateException("The transaction cannot be read")

/** A relation of a transaction to be merged cannot be read, and the merge would lose it. */
class UnreadableRelationException : IllegalStateException("A relation cannot be read")

/** The two transactions are related already, in another way: [existing]. */
class RelationConflictException(val existing: Relation) : IllegalStateException("The transactions are related")

/** Something that was newly selected is not available. */
class SelectionRefused(val problems: List<SelectionProblem>) : IllegalArgumentException("A selection was refused")

/**
 * Transactions in the database of [FinanceRepository], read and written row by row. All functions are
 * main-safe.
 *
 * Reads throw what makes the storage unavailable and work with a read-only catalog. A change needs a
 * readable catalog ([ReadOnlyCatalogException]) and is made as a whole or not at all. Besides the
 * exceptions above it throws [skobkin.bankrobber.finance.transactions.TransactionRefused] for a broken
 * rule, and what the storage fails with. If it throws, nothing was changed; only when a commit failed and
 * the disk could not be read afterwards is that not certain, and the old revision then tells.
 */
interface TransactionRepository {
    /**
     * Rises after every change here or in the catalog, and whenever everything was read again; after a
     * key that failed only if that ended in another state.
     */
    val changes: StateFlow<Long>

    /** At most [limit] entries after [after]; the first page for null. */
    suspend fun page(query: TransactionQuery, after: Cursor?, limit: Int): TransactionPage

    /** How many rows each review state has, unreadable ones included. */
    suspend fun counts(): Map<Review, Int>

    suspend fun find(id: TransactionId): TransactionLookup

    /** The transactions that the event is linked to. */
    suspend fun ofEvent(eventId: String): List<TransactionEntry>

    /**
     * How many transactions the event is linked to, null if not known. Never opens the storage or fails.
     * It waits for a running operation; the caller can cancel the wait, for example by a timeout.
     */
    suspend fun linkCount(eventId: String): Int?

    /** How many events are linked to a transaction, null if not known. As [linkCount] otherwise. */
    suspend fun linkedEvents(): Int?

    /**
     * A new transaction is stored only if each notification of it has no link, or exactly the confirmed ones;
     * otherwise [EventTakenException].
     */
    suspend fun save(edit: TransactionEdit): StoredTransaction

    suspend fun review(id: TransactionId, base: Long, saveAs: SaveAs): StoredTransaction

    suspend fun settle(id: TransactionId, base: Long, settlement: Settlement): StoredTransaction

    /**
     * Links and relations are sets: adding what is there and removing what is not change nothing. An
     * [eventId] to add has to be a canonical UUID, as that of every recorded event is.
     */
    suspend fun link(id: TransactionId, eventId: String)

    suspend fun unlink(id: TransactionId, eventId: String)

    suspend fun relate(relation: Relation)

    suspend fun unrelate(relation: Relation)

    /**
     * Puts [replacement] in the place of [existing], between the same two transactions, as one change.
     * Refused with [StaleRelationException] if [existing] is not the relation of the pair any more.
     */
    suspend fun replaceRelation(existing: Relation, replacement: Relation)

    /** Makes one transfer of two transactions. */
    suspend fun merge(request: MergeRequest): StoredTransaction

    /** Removes the transaction with its links and relations. */
    suspend fun delete(id: TransactionId, base: Long)
}
