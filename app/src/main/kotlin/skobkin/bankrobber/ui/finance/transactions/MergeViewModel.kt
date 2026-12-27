package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.Linked
import skobkin.bankrobber.finance.transactions.MergeChoices
import skobkin.bankrobber.finance.transactions.MergeField
import skobkin.bankrobber.finance.transactions.MergePlan
import skobkin.bankrobber.finance.transactions.Pick
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionRefused
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.issues
import skobkin.bankrobber.finance.transactions.merged
import skobkin.bankrobber.finance.transactions.payingAndReceiving
import skobkin.bankrobber.finance.transactions.planMerge
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.MergeRequest
import skobkin.bankrobber.storage.MergeSource
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.storage.StaleMergeException
import skobkin.bankrobber.storage.StaleTransactionException
import skobkin.bankrobber.storage.TransactionGoneException
import skobkin.bankrobber.storage.TransactionLookup
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.storage.UnreadableRelationException
import skobkin.bankrobber.storage.UnreadableTransactionException
import skobkin.bankrobber.ui.finance.institutions.EntityViewModel
import skobkin.bankrobber.ui.finance.institutions.Outcome

/** One of the two as the preview shows it. */
data class MergeEntry(
    val revision: Long,
    val linked: Linked,
    val evidence: List<Evidence>,
    val relations: List<Related>,
) {
    val source: MergeSource
        get() = MergeSource(linked.transaction.id, revision, linked.events, linked.relations)
}

sealed interface MergePreview {
    data object Loading : MergePreview

    data object Failed : MergePreview

    /** [started] tells the entry the merge was started from from the chosen one. */
    data class Gone(val started: Boolean) : MergePreview

    data class Unreadable(val started: Boolean) : MergePreview

    data class Found(val survivor: MergeEntry, val absorbed: MergeEntry, val plan: MergePlan) : MergePreview {
        /** The side that pays is shown first, whichever the merge was started from. */
        private val sides = payingAndReceiving(survivor, absorbed) { it.linked.transaction.type }
        val directed: Boolean get() = sides != null
        val paying: MergeEntry get() = sides?.first ?: survivor
        val receiving: MergeEntry get() = sides?.second ?: absorbed
    }
}

/** The answers, with what they were given about. */
@Serializable
private data class MergeAnswers(
    val basis: String,
    val picks: Map<MergeField, Pick> = emptyMap(),
    val dropClassifications: Boolean = false,
)

/** The preview of one transfer made of the two, started from [survivorId]. */
class MergeViewModel(
    finance: FinanceRepository,
    private val transactions: TransactionRepository,
    private val events: EventRepository,
    private val saved: SavedStateHandle,
    val survivorId: TransactionId,
    private val absorbedId: TransactionId,
) : EntityViewModel(finance) {
    var preview: MergePreview by mutableStateOf(MergePreview.Loading)
        private set

    // What does not decode is asked anew; it holds nothing that was typed.
    private var answers: MergeAnswers? by mutableStateOf(
        saved.get<String>(ANSWERS)?.let {
            try {
                Json.decodeFromString(MergeAnswers.serializer(), it)
            } catch (_: IllegalArgumentException) {
                null
            }
        },
    )

    // Loads and the merge take turns.
    private val turns = Mutex()

    /** The value of changes after the last failed load, which may have caused it itself. */
    private var failedAt: Long? = null

    val picks: Map<MergeField, Pick> get() = answers?.picks.orEmpty()

    val dropConfirmed: Boolean get() = answers?.dropClassifications == true

    /** Changes with everything that the answers depend on. */
    val basis: String? get() = (preview as? MergePreview.Found)?.let(::basisOf)

    /** Every conflict has a choice, and a loss of classifications is confirmed. */
    val answered: Boolean
        get() {
            val plan = (preview as? MergePreview.Found)?.plan as? MergePlan.Preview ?: return false
            return plan.conflicts.all { it in picks } && (!plan.classifications || dropConfirmed)
        }

    init {
        viewModelScope.launch {
            transactions.changes.collect { turns.withLock { if (it != failedAt) load() } }
        }
    }

    fun refresh() {
        viewModelScope.launch { turns.withLock { load() } }
    }

    fun pick(field: MergeField, pick: Pick) = answer { it.copy(picks = it.picks + (field to pick)) }

    fun confirmDrop() = answer { it.copy(dropClassifications = true) }

    /**
     * What stands in the way of approving the transfer, null if none can be made of the two. What
     * depends on a choice that is still open is left out.
     */
    fun gaps(catalog: FinanceCatalog): List<Issue>? {
        val found = preview as? MergePreview.Found ?: return null
        val plan = found.plan as? MergePlan.Preview ?: return null
        val choices = MergeChoices(plan.conflicts.associateWith { picks[it] ?: Pick.FIRST }, true)
        val result: Transaction = try {
            merged(found.survivor.linked, found.absorbed.linked, choices, 0).transaction
        } catch (_: TransactionRefused) {
            return null
        }
        val open = MergeField.ORIGINAL in plan.conflicts && MergeField.ORIGINAL !in picks
        return issues(result, catalog).filterNot { open && it == Issue.OriginalIncomplete }
    }

    fun merge(approve: Boolean) {
        val found = preview as? MergePreview.Found ?: return
        if (ending || !answered) return
        if (approve && gaps(currentCatalog() ?: return)?.isEmpty() != true) return
        val shown = basisOf(found)
        val choices = MergeChoices(picks, dropConfirmed)
        val request = MergeRequest(found.survivor.source, found.absorbed.source, choices, approve)
        exclusive(R.string.merge_failed) {
            turns.withLock {
                // A load may have come in between, and with it other values than the confirmed ones.
                if (basis == shown) send(request)
            }
        }
    }

    /** Leaves the preview, which is not possible while the merge runs. */
    fun close() {
        if (!busy) finish(Outcome.CLOSED)
    }

    /**
     * Sends the request once. Whatever goes wrong, what became of it is found out by reading: a commit
     * that could not be verified may have arrived.
     */
    private suspend fun send(request: MergeRequest) {
        var failure: Int? = null
        try {
            transactions.merge(request)
            finish(Outcome.SAVED)
            return
        } catch (e: CancellationException) {
            throw e
        } catch (_: StaleMergeException) {
            changed()
        } catch (_: StaleTransactionException) {
            changed()
        } catch (_: TransactionGoneException) {
            // The load says which one.
        } catch (_: UnreadableTransactionException) {
            // The load says so.
        } catch (_: UnreadableRelationException) {
            failure = R.string.merge_relation_unreadable
        } catch (_: TransactionRefused) {
            failure = R.string.merge_refused
        } catch (_: NotWritableException) {
            failure = R.string.finance_failed_not_writable
        } catch (_: ReadOnlyCatalogException) {
            failure = R.string.finance_failed_read_only
        } catch (_: Exception) {
            failure = R.string.merge_failed
        }
        load()
        if (!ending && failure != null) error = failure
    }

    /** The answers were about something else: they are dropped and have to be given again. */
    private fun changed() {
        keep(null)
        error = R.string.merge_changed
    }

    private fun answer(change: (MergeAnswers) -> MergeAnswers) {
        if (ending || busy) return
        val current = basis ?: return
        keep(change(answers?.takeIf { it.basis == current } ?: MergeAnswers(current)))
    }

    private fun keep(next: MergeAnswers?) {
        answers = next
        saved[ANSWERS] = next?.let { Json.encodeToString(MergeAnswers.serializer(), it) }
    }

    private suspend fun load() {
        if (ending) return
        val next = try {
            read() ?: return
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failedAt = transactions.changes.value
            MergePreview.Failed
        }
        if (next is MergePreview.Found) {
            val basis = basisOf(next)
            val old = answers
            if (old != null && old.basis != basis) changed()
            if (answers == null) keep(MergeAnswers(basis))
        }
        preview = next
    }

    /** Null once the merge has happened. */
    private suspend fun read(): MergePreview? {
        val first = transactions.find(survivorId)
        val second = transactions.find(absorbedId)
        if (first is TransactionLookup.Found && second is TransactionLookup.Missing &&
            absorbedId in first.stored.transaction.mergedFrom
        ) {
            finish(Outcome.SAVED)
            return null
        }
        return when {
            first is TransactionLookup.Missing -> MergePreview.Gone(started = true)
            // Before a missing other one: the merge may have happened, which this entry cannot tell then.
            first !is TransactionLookup.Found -> MergePreview.Unreadable(started = true)
            second is TransactionLookup.Missing -> MergePreview.Gone(started = false)
            second !is TransactionLookup.Found -> MergePreview.Unreadable(started = false)
            else -> {
                val survivor = entry(survivorId, first)
                val absorbed = entry(absorbedId, second)
                MergePreview.Found(survivor, absorbed, planMerge(survivor.linked, absorbed.linked))
            }
        }
    }

    private suspend fun entry(id: TransactionId, found: TransactionLookup.Found) = MergeEntry(
        found.stored.revision,
        Linked(found.stored.transaction, found.events, found.relations, found.unreadableRelations),
        events.evidenceOf(found.events),
        found.relations.sortedBy { it.kind }.mapNotNull { relation ->
            when (val other = transactions.find(if (relation.from == id) relation.to else relation.from)) {
                is TransactionLookup.Found -> Related(relation, other.stored.transaction)
                TransactionLookup.Unreadable -> Related(relation, null)
                TransactionLookup.Missing -> null
            }
        },
    )

    private fun basisOf(found: MergePreview.Found): String =
        listOf(found.survivor, found.absorbed).joinToString("|") { entry ->
            val relations = entry.linked.relations.map { "${it.from.value}>${it.to.value}:${it.kind}" }
            "${entry.revision};${entry.linked.events.sorted()};${relations.sorted()};${entry.linked.unreadableRelations}"
        }

    private companion object {
        const val ANSWERS = "mergeAnswers"
    }
}
