package skobkin.bankrobber.ui.finance.processing

import kotlinx.coroutines.flow.MutableStateFlow
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.storage.Alert
import skobkin.bankrobber.storage.Committed
import skobkin.bankrobber.storage.Counterparts
import skobkin.bankrobber.storage.DecisionEntry
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.DecisionPage
import skobkin.bankrobber.storage.EvaluationInputs
import skobkin.bankrobber.storage.Item
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.storage.Walk

/** Decision rows in memory, the newest last. Only what the screens use. */
class FakeProcessingRepository : ProcessingRepository {
    override val state = MutableStateFlow<ProcessingState>(ProcessingState.Ready())

    val rows = LinkedHashMap<String, DecisionLookup>()
    var pageSize = Int.MAX_VALUE
    val calls = mutableListOf<String>()

    /** What [item] gives, else the one row of the event. */
    var alerts: List<String>? = null
    var links: (String) -> List<TransactionEntry> = { emptyList() }
    var found = Counterparts()

    /** Thrown by [page] while set. */
    var pageFailure: Exception? = null

    /** Thrown by the next action, which then changes nothing. */
    var failure: Exception? = null

    /** Runs inside the failing action: what another writer did meanwhile. */
    var beforeFailure: () -> Unit = {}

    fun put(eventId: String, state: DecisionState, decision: Decision = Decision()) {
        val revision = (rows[eventId] as? DecisionLookup.Found)?.revision ?: 0
        rows[eventId] = DecisionLookup.Found(state, revision + 1, decision)
    }

    override suspend fun open() = Unit

    override suspend fun decision(eventId: String) = rows[eventId] ?: DecisionLookup.Missing

    var pagesRead = 0
        private set

    override suspend fun page(state: DecisionState, after: Long?, limit: Int): DecisionPage {
        pagesRead++
        pageFailure?.let { throw it }
        val all = rows.entries.reversed()
            .filter { (it.value as? DecisionLookup.Found)?.state.let { found -> found == null || found == state } }
        val from = after?.toInt() ?: 0
        val entries = all.drop(from).take(minOf(limit, pageSize)).map { DecisionEntry(it.key, it.value) }
        val next = from + entries.size
        return DecisionPage(entries, next.toLong().takeIf { next < all.size })
    }

    override suspend fun item(eventId: String) =
        Item((alerts ?: listOf(eventId)).map { Alert(it, decision(it), links(it)) })

    override suspend fun counterparts(proposal: Transaction) = found

    private fun act(call: String, change: () -> Unit) {
        calls += call
        failure?.let {
            failure = null
            beforeFailure()
            throw it
        }
        change()
    }

    private fun end(eventIds: Set<String>) = eventIds.forEach {
        put(it, DecisionState.DONE, (rows[it] as? DecisionLookup.Found)?.decision ?: Decision())
    }

    /** The last argument of each link and dismissal. */
    val asItems = mutableListOf<Boolean>()

    override suspend fun linkEvidence(eventIds: Set<String>, target: TransactionId, revision: Long, asItem: Boolean) {
        asItems += asItem
        act("link ${eventIds.sorted()} ${target.value} $revision") { end(eventIds) }
    }

    override suspend fun dismiss(eventIds: Set<String>, asItem: Boolean) {
        asItems += asItem
        act("dismiss ${eventIds.sorted()}") { end(eventIds) }
    }

    override suspend fun leaveAllUncertain() = act("leave all") {
        end(rows.filterValues { (it as? DecisionLookup.Found)?.state == DecisionState.UNCERTAIN }.keys.toSet())
    }

    override suspend fun markHandled(eventId: String?) = act("handled $eventId") { end(setOfNotNull(eventId)) }

    override suspend fun sweep(): Boolean {
        calls += "sweep"
        return true
    }

    override suspend fun change(transform: (ProcessingSettings) -> ProcessingSettings) = unused()
    override suspend fun completeSwitch(): Boolean = unused()
    override suspend fun walk(limit: Int): Walk = unused()
    override suspend fun retryUnreadable(): Boolean = unused()
    override suspend fun resetToOff() = unused()
    override suspend fun lookForMissed() = unused()
    override suspend fun ignoreMissed() = unused()
    override suspend fun next(limit: Int): List<String> = unused()
    override suspend fun commit(eventId: String, evaluation: Evaluation, inputs: EvaluationInputs): Committed = unused()
    override suspend fun leaveWaiting(eventIds: Set<String>) = unused()
    override suspend fun processPending() = unused()

    private fun unused(): Nothing = error("No screen calls it")
}
