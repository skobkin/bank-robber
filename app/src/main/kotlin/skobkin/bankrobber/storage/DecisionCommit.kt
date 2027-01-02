package skobkin.bankrobber.storage

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.rules.OriginKind
import skobkin.bankrobber.finance.rules.Outcome
import skobkin.bankrobber.finance.rules.UnusedReason
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.finance.transactions.TransactionRefused
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.Judged
import skobkin.bankrobber.processing.ProcessingRecord
import skobkin.bankrobber.processing.Source
import java.security.MessageDigest

/** A temporary failure is tried this often, then the event is a problem. */
private const val ATTEMPTS = 5

/**
 * What the current settings, rules and catalog say about which waiting rows can be decided. Made and used
 * in one hold of the lock of the store.
 */
internal class Waiting(
    private val record: ProcessingRecord,
    private val catalog: FinanceState.Ready,
    rules: RulesState,
) {
    private val on = record.eligibility.settings.sources(catalog.catalog.institutions.values)

    /** Changes with the settings, the rules and the catalog. */
    val stamp: String by lazy { stampOf(record, catalog, rules) }

    /** The banks of the row that were on when it was recorded and for which it is free to go now. */
    fun free(decision: Decision): Set<InstitutionId> {
        val app = decision.app ?: return emptySet()
        val position = decision.position ?: return emptySet()
        return decision.eligible.filterTo(mutableSetOf()) {
            val source = Source(it, app)
            source in on && record.eligibility.inCurrentSpanOrContinued(source, position)
        }
    }

    /** Whether the row is to be decided now: free to go, and not found to wait for its matched bank. */
    fun offered(decision: Decision): Boolean =
        free(decision).isNotEmpty() && (decision.waitsFor.isEmpty() || decision.waitStamp != stamp)
}

/** What a row that ended in an error keeps of the evaluation. */
internal fun Evaluation.errorReasons(): List<String> = listOfNotNull(error?.name)

internal fun Evaluation.invalidRules(): List<String> =
    unused.filter { it.reason == UnusedReason.INVALID }.map { it.rule.value }

private fun stampOf(record: ProcessingRecord, catalog: FinanceState.Ready, rules: RulesState): String {
    fun <T> entities(serializer: KSerializer<T>, values: Map<*, T>) =
        values.entries.sortedBy { it.key.toString() }.map { LosslessJson.encode(serializer, it.value) }

    val ready = rules as? RulesState.Ready
    val parts = with(catalog.catalog) {
        listOf(record.eligibility.settings.default.name, record.eligibility.settings.paused.toString()) +
            record.eligibility.settings.institutions.entries.map { "${it.key.value}=${it.value}" }.sorted() +
            entities(Institution.serializer(), institutions) +
            entities(Account.serializer(), accounts) +
            entities(Card.serializer(), cards) +
            entities(Currency.serializer(), currencies) +
            catalog.unreadable.toString() +
            ready?.rules.orEmpty().map { "${it.rule.id.value}:${it.revision}" }.sorted() +
            ready?.unreadable.orEmpty().size.toString()
    }
    return MessageDigest.getInstance("SHA-256").digest(parts.joinToString("\u0000").toByteArray())
        .joinToString("") { "%02x".format(it) }
}

/**
 * The one decision about a waiting event. Everything from the first check to the write happens in one hold
 * of the lock of the store, so that nothing can change in between but the event history, which is asked
 * directly before the write.
 */
internal class DecisionCommit(
    private val store: FinanceStore,
    private val events: EventRepository,
    private val transactions: SqliteTransactionRepository,
    private val commit: (SQLiteDatabase, () -> Unit) -> Unit,
    private val lookups: LookupSource,
) {
    /** What the checks decided, to be written if the event is still there. */
    private class Plan(val result: Committed, val write: (suspend () -> Unit)? = null)

    suspend fun commit(eventId: String, evaluation: Evaluation, inputs: EvaluationInputs): Committed = try {
        store.locked {
            store.ready()
            store.outageOnKeyFailure {
                try {
                    decide(store.database(), eventId, evaluation, inputs)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: KeyLostException) {
                    throw e
                } catch (e: KeystoreUnavailableException) {
                    throw e
                } catch (_: Exception) {
                    failed(eventId)
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Committed.Unavailable
    }

    private suspend fun decide(
        db: SQLiteDatabase,
        eventId: String,
        evaluation: Evaluation,
        inputs: EvaluationInputs,
    ): Committed {
        // 1
        val row = when (val found = store.readDecision(db, eventId)) {
            DecisionLookup.Missing -> return Committed.Handled
            DecisionLookup.Unreadable -> {
                store.block(db, eventId)
                return Committed.Blocked
            }
            is DecisionLookup.Found -> found
        }
        // 2
        if (row.state != DecisionState.WAITING) return Committed.Handled
        val stored = store.readProcessing(db)
        if (stored !is StoredProcessing.Stored) {
            if (stored is StoredProcessing.Damaged) store.publishProcessing(db, stored)
            return Committed.Waits
        }
        // The spans do not yet show a change of the catalog that was made without its switch.
        if (store.unmadeSwitch) return Committed.Waits
        val plan = check(db, eventId, row.decision, stored.record, evaluation, inputs)
        // 3: asked directly before the write. What follows from the other checks is dropped with the event.
        when (events.exists(eventId)) {
            null -> return Committed.Unavailable
            false -> {
                store.writeDecisions(commit, mapOf(eventId to null))
                return Committed.Dropped
            }
            true -> Unit
        }
        plan.write?.invoke()
        return plan.result
    }

    /** Checks 4 to 14, the first that applies. Writes nothing by itself. */
    private suspend fun check(
        db: SQLiteDatabase,
        eventId: String,
        decision: Decision,
        record: ProcessingRecord,
        evaluation: Evaluation,
        inputs: EvaluationInputs,
    ): Plan {
        fun write(
            state: DecisionState,
            next: Decision,
            result: Committed = Committed.Decided(state),
        ) = Plan(result) {
            store.writeDecisions(commit, mapOf(eventId to Judged(state, next)))
        }
        val base = decision.copy(waitsFor = emptySet(), waitStamp = null)

        // 4
        if (linked(db, eventId)) {
            return Plan(Committed.TakenByOwner) {
                val owned = store.ownerRows(db, listOf(eventId))
                val notes = if (owned.unwalked.isEmpty()) null else lookAtNotes(db)
                store.writeDecisions(commit, owned.rows) { notes?.add(it, owned.unwalked) }
            }
        }
        // 5
        val catalog = store.ready()
        val waiting = Waiting(record, catalog, store.rules.value)
        val free = waiting.free(decision)
        if (free.isEmpty()) return Plan(Committed.Waits)
        // 6
        if (inputs.catalog != catalog || inputs.rules != store.rules.value || inputs.lookups != lookups.state.value) {
            return Plan(Committed.EvaluateAgain)
        }
        val judged = base.copy(result = evaluation.outcome.name, reasons = emptyList(), rules = emptyList())
        when (evaluation.outcome) {
            // 7
            Outcome.SKIPPED, Outcome.EXCLUDED -> return write(
                DecisionState.DONE,
                judged.copy(
                    reasons = listOfNotNull(evaluation.skipped?.name),
                    rules = evaluation.excluding.map { it.value },
                ),
            )
            // 8
            Outcome.ERROR -> return write(
                DecisionState.PROBLEM,
                judged.copy(
                    reasons = evaluation.errorReasons(),
                    rules = evaluation.invalidRules(),
                ),
            )
            // 9
            Outcome.UNMATCHED -> return write(DecisionState.UNMATCHED, judged)
            Outcome.COMPLETE, Outcome.REVIEW -> Unit
        }
        // 10
        val matched = inputs.rules.rules.filter { it.rule.id in evaluation.matched }
            .mapTo(mutableSetOf()) { it.rule.institutionId }
        val proposed = judged.copy(
            reasons = evaluation.openPoints.map { it.reason.name }.distinct(),
            rules = evaluation.matched.map { it.value },
            defaults = evaluation.origins.filterValues { origins -> origins.any { it.kind == OriginKind.DEFAULT } }
                .keys.map { it.name },
        )
        if (matched.none { it in decision.eligible || it in decision.uncertain }) {
            return write(DecisionState.DONE, judged.copy(reasons = listOf(Decision.BANK_OFF)))
        }
        // Without a result, as every uncertain row: ending it leaves it as left for manual use.
        if (matched.none { it in decision.eligible }) {
            return write(DecisionState.UNCERTAIN, proposed.copy(result = null))
        }
        if (matched.none { it in free }) {
            val next = decision.copy(waitsFor = matched intersect decision.eligible, waitStamp = waiting.stamp)
            if (next == decision) return Plan(Committed.Waits)
            return write(DecisionState.WAITING, next, Committed.Waits)
        }
        fun task(reason: String) =
            write(DecisionState.TASK, proposed.copy(reasons = listOf(reason) + proposed.reasons))
        // The walk has still to learn of a linked event, which may be an update of this one.
        if (anyNotedEvent(db)) return Plan(Committed.Waits)
        // 11
        val related = decision.related.map { store.readDecision(db, it) }
        if (related.any { it is DecisionLookup.Found && it.state == DecisionState.WAITING && waiting.offered(it.decision) }) {
            return Plan(Committed.Waits)
        }
        if (decision.marked || related.any(::financial)) return task(Decision.POSSIBLE_UPDATE)
        // 12
        if (evaluation.outcome == Outcome.REVIEW) return write(DecisionState.TASK, proposed)
        val proposal = checkNotNull(evaluation.proposal)
        // 13
        if (proposal.type == TransactionType.TRANSFER) {
            val found = transactions.counterpartsOf(db, proposal)
            if (found.more || found.entries.isNotEmpty()) return task(Decision.POSSIBLE_COUNTERPART)
        }
        // 14
        val id = TransactionId.random()
        val transaction = try {
            transactions.record(null, proposal.copy(id = id), SaveAs.NEEDS_REVIEW, catalog.catalog)
        } catch (_: TransactionRefused) {
            return task(Decision.REFUSED)
        } catch (_: SelectionRefused) {
            return task(Decision.REFUSED)
        }
        val values = transactions.sealed(db, StoredTransaction(transaction, 1))
        val done = Judged(DecisionState.DONE, proposed.copy(transactionId = id.value))
        return Plan(Committed.Created(id)) {
            // One commit: the transaction, its link and DONE. The row tells whether it arrived.
            store.writeDecisions(commit, mapOf(eventId to done)) {
                transactions.insert(it, id, values)
                transactions.insertEvent(it, id, eventId)
            }
        }
    }

    /** Counts a failure in the row, which may pass. If that cannot be written either, the store is at fault. */
    private suspend fun failed(eventId: String): Committed {
        store.ready()
        val db = store.database()
        val row = store.readDecision(db, eventId) as? DecisionLookup.Found ?: return Committed.Unavailable
        if (row.state != DecisionState.WAITING) return Committed.Handled
        val attempts = row.decision.attempts + 1
        val next = if (attempts < ATTEMPTS) {
            Judged(DecisionState.WAITING, row.decision.copy(attempts = attempts))
        } else {
            val given = row.decision.copy(attempts = attempts, reasons = listOf(Decision.TEMPORARY))
            Judged(DecisionState.PROBLEM, given)
        }
        store.writeDecisions(commit, mapOf(eventId to next))
        return Committed.Failed
    }

    /** Whether an earlier post may be about money. One that is gone or cannot be read may be. */
    private fun financial(earlier: DecisionLookup): Boolean = earlier !is DecisionLookup.Found ||
        earlier.state != DecisionState.UNMATCHED && earlier.decision.result !in NOT_FINANCIAL

    private companion object {
        val NOT_FINANCIAL = setOf(Outcome.SKIPPED.name, Outcome.EXCLUDED.name, Outcome.UNMATCHED.name)
    }
}

/** Whether any transaction, also a draft or an unreadable one, names the event. */
internal fun linked(db: SQLiteDatabase, eventId: String): Boolean {
    val query = "SELECT EXISTS(SELECT 1 FROM transaction_events WHERE event_id = ?)"
    return DatabaseUtils.longForQuery(db, query, arrayOf(eventId)) > 0
}
