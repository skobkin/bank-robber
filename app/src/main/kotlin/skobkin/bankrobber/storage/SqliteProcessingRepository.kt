package skobkin.bankrobber.storage

import android.database.DatabaseErrorHandler
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.rules.Evaluation
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.Eligibility
import skobkin.bankrobber.processing.Existing
import skobkin.bankrobber.processing.Judged
import skobkin.bankrobber.processing.Post
import skobkin.bankrobber.processing.ProcessingRecord
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.processing.Seen
import skobkin.bankrobber.processing.Source
import skobkin.bankrobber.processing.Step
import skobkin.bankrobber.processing.changedTo
import skobkin.bankrobber.processing.enteredLifetime
import skobkin.bankrobber.processing.linkedSources
import skobkin.bankrobber.processing.reconciled
import skobkin.bankrobber.processing.repaired
import skobkin.bankrobber.processing.resetRecord
import skobkin.bankrobber.processing.searched
import skobkin.bankrobber.processing.switchPending
import skobkin.bankrobber.processing.walked
import skobkin.bankrobber.processing.withGaps
import java.io.File

/** The most rows that a reset decrypts in one hold of the lock. */
private const val CHUNK = 50

/** The first version of the database that has the tables of processing. */
private const val PROCESSING_VERSION = 4

/**
 * The record of background processing and the decisions about events, on the database of the
 * [FinanceStore]. A position that a commit depends on is read from [events] under the lock of the store,
 * directly before it.
 */
class SqliteProcessingRepository internal constructor(
    private val store: FinanceStore,
    private val events: EventRepository,
    private val lookups: LookupSource,
    private val now: () -> Long = System::currentTimeMillis,
    private val commit: (SQLiteDatabase, () -> Unit) -> Unit = store::transaction,
) : ProcessingRepository {
    override val state: StateFlow<ProcessingState> = store.processing

    private val transactions = SqliteTransactionRepository(store, now, commit)
    private val decisions = DecisionCommit(store, events, transactions, commit, lookups)

    /**
     * Waiting rows that were found not to be offered, by the revision they had, for as long as [under] is
     * what decides it. Touched only under the lock of the store.
     */
    private class PassedOver(val under: Pair<Eligibility, String>) {
        val rows = mutableMapOf<String, Long>()
    }

    private var passedOver: PassedOver? = null

    override suspend fun open() = store.open()

    override suspend fun change(transform: (ProcessingSettings) -> ProcessingSettings) = locked { db ->
        val catalog = store.ready()
        val institutions = catalog.catalog.institutions.values
        val stored = when (val found = read(db)) {
            is StoredProcessing.Damaged -> throw DamagedProcessingException()
            StoredProcessing.None -> StoredProcessing.Stored(found.revision, ProcessingRecord())
            is StoredProcessing.Stored -> found
        }
        // Read here, directly before the commit: no other switch or walk can come between the two.
        val position = events.position()
        val old = stored.record.eligibility.settings
        val settings = transform(old)
        // An open switch is completed with this position too, so without one nothing may be turned on.
        val turnsOn = (settings.sources(institutions) - old.sources(institutions)).isNotEmpty()
        if (turnsOn && position == null) throw EventsUnavailableException()
        val next = stored.record.changedTo(
            settings,
            institutions,
            !catalog.readOnly,
            institutions,
            position,
            events.lastKnown(),
            store.unmadeSwitch,
        )
        val repairs = store.unmadeSwitch
        if (next != stored.record || repairs) {
            val written = store.writeProcessing(commit, stored, next, repairs = repairs)
            store.completeSwitch(commit, events, written)
        }
    }

    override suspend fun completeSwitch(): Boolean = orElse(false) {
        locked { db ->
            val stored = read(db) as? StoredProcessing.Stored ?: return@locked true
            val catalog = store.ready()
            val institutions = catalog.catalog.institutions.values
            val next = stored.record.reconciled(
                institutions,
                !catalog.readOnly,
                events.position(),
                store.unmadeSwitch,
            )
            val repairs = store.unmadeSwitch
            if (next != stored.record || repairs) store.writeProcessing(commit, stored, next, repairs = repairs)
            !pending(next, catalog)
        }
    }

    override suspend fun walk(limit: Int): Walk {
        require(limit > 0)
        return orElse(Walk.UNAVAILABLE) {
            val notes = locked { db ->
                val notes = notedEvents(db)
                if (null in notes) {
                    val gone: suspend (SQLiteDatabase) -> Boolean = { null !in notedEvents(it) }
                    store.committed(db, commit, gone) { db.rewriteNotes() }
                }
                notes.filterNotNull()
            }
            var ahead: EventPosition? = null
            if (notes.isNotEmpty()) {
                val noted = notes.map { it to events.find(it) }
                if (noted.any { it.second == EventLookup.Unavailable }) return@orElse Walk.UNAVAILABLE
                val versions = versions(noted.mapNotNull { (it.second as? EventLookup.Found)?.event })
                    ?: return@orElse Walk.UNAVAILABLE
                // In insertion order, as keys are recorded.
                for ((eventId, found) in noted.sortedBy { (it.second as? EventLookup.Found)?.event?.seq }) {
                    val kept = locked { takeUp(it, eventId, found, versions) }
                    ahead = ahead ?: kept
                }
            }
            val walk = follow(limit, ahead) ?: search(limit)
            // The note that was not reached yet is for the next call.
            if (ahead != null && walk == Walk.NOTHING) Walk.MORE else walk
        }
    }

    override suspend fun decision(eventId: String): DecisionLookup = locked { store.readDecision(it, eventId) }

    override suspend fun retryUnreadable(): Boolean = orElse(false) { repair() }

    override suspend fun resetToOff() {
        var lifetime = ""
        val rows = locked { db ->
            if (read(db) !is StoredProcessing.Damaged) return@locked null
            lifetime = (events.position() ?: throw EventsUnavailableException()).lifetime
            decisionIds(db)
        } ?: return
        val boundary = provenBoundary(rows, lifetime)
        locked { db ->
            val stored = read(db) as? StoredProcessing.Damaged ?: return@locked
            val position = events.position() ?: throw EventsUnavailableException()
            val catalog = store.ready()
            val record = resetRecord(
                catalog.catalog.institutions.values,
                !catalog.readOnly,
                // A history made anew meanwhile has nothing that the boundary would be about.
                boundary?.takeIf { it.lifetime == position.lifetime },
                position,
                now(),
            )
            store.writeProcessing(commit, stored, record, repairs = true)
        }
    }

    override suspend fun lookForMissed() = changeRecord { record ->
        val missed = record.missed?.takeIf { it.search == null } ?: return@changeRecord record
        record.copy(missed = missed.copy(search = EventPosition(missed.until.lifetime, 0)))
    }

    override suspend fun ignoreMissed() = changeRecord { it.copy(missed = null) }

    override suspend fun next(limit: Int): List<String> {
        require(limit > 0)
        // Rows are made in the order of their events, so the oldest come first. Those remembered as not
        // offered are dropped here, so that a backlog of them costs no more than this.
        val rows = locked { db ->
            val waiting = waitingRows(db)
            val record = if (waiting.isEmpty()) null else recordOf(db)
            if (record == null) return@locked emptyList()
            val under = record.eligibility to Waiting(record, store.ready(), store.rules.value).stamp
            val passed = passedOver?.takeIf { it.under == under }?.rows.orEmpty()
            waiting.filterNot { (eventId, revision) -> passed[eventId] == revision }
        }
        val found = mutableListOf<Pair<EventPosition, String>>()
        var lifetimes = emptyList<String>()
        for (chunk in rows.chunked(CHUNK)) {
            if (found.size == limit) break
            locked { db ->
                val record = recordOf(db) ?: return@locked
                lifetimes = record.eligibility.lifetimes
                val waiting = Waiting(record, store.ready(), store.rules.value)
                val under = record.eligibility to waiting.stamp
                val passed = passedOver?.takeIf { it.under == under } ?: PassedOver(under).also { passedOver = it }
                for ((eventId, revision) in chunk) {
                    if (found.size == limit) break
                    if (passed.rows[eventId] == revision) continue
                    when (val row = store.readDecision(db, eventId)) {
                        DecisionLookup.Unreadable -> store.block(db, eventId)
                        is DecisionLookup.Found -> {
                            val position = row.decision.position
                            if (row.state != DecisionState.WAITING) continue
                            if (position == null || !waiting.offered(row.decision)) {
                                passed.rows[eventId] = revision
                            } else if (!held(db, waiting, row.decision)) {
                                found += position to eventId
                            }
                        }
                        DecisionLookup.Missing -> Unit
                    }
                }
            }
        }
        return found.sortedWith(compareBy({ lifetimes.indexOf(it.first.lifetime) }, { it.first.seq })).map { it.second }
    }

    override suspend fun commit(eventId: String, evaluation: Evaluation, inputs: EvaluationInputs): Committed =
        decisions.commit(eventId, evaluation, inputs)

    override suspend fun linkEvidence(
        eventIds: Set<String>,
        target: TransactionId,
        revision: Long,
        asItem: Boolean,
    ) = locked { db ->
        if (store.ready().readOnly) throw ReadOnlyCatalogException()
        requireWholeItems(db, eventIds, asItem)
        transactions.addEvidence(db, target, revision, eventIds)
    }

    override suspend fun dismiss(eventIds: Set<String>, asItem: Boolean) = locked { db ->
        requireWholeItems(db, eventIds, asItem)
        finish(db, eventIds, Decision.DISMISSED) { it != DecisionState.DONE }
    }

    override suspend fun leaveAllUncertain() = locked { store.finishUncertain(commit) }

    override suspend fun leaveWaiting(eventIds: Set<String>) = locked { db ->
        finish(db, eventIds, Decision.LEFT_FOR_MANUAL_USE) { it == DecisionState.WAITING }
    }

    override suspend fun markHandled(eventId: String?) = locked { db ->
        val stored = read(db) as? StoredProcessing.Stored
        if (eventId == null) {
            if (stored != null) {
                write(stored, Step(stored.record.withGaps { it.eventId != null }))
            }
            return@locked
        }
        val row = store.readDecision(db, eventId)
        val handled = when {
            row == DecisionLookup.Unreadable -> Decision(result = Decision.HANDLED)
            else -> placeholder(row)?.copy(result = Decision.HANDLED) ?: return@locked
        }
        val rows = mapOf(eventId to Judged(DecisionState.DONE, handled))
        if (stored == null) {
            store.writeDecisions(commit, rows)
        } else {
            write(stored, Step(stored.record.withGaps { it.eventId != eventId }, rows))
        }
    }

    override suspend fun processPending() = locked { db ->
        val stored = read(db) as? StoredProcessing.Stored ?: return@locked
        val catalog = store.ready()
        val institutions = catalog.catalog.institutions
        val repaired = stored.record.reconciled(
            institutions.values,
            !catalog.readOnly,
            events.position(),
            store.unmadeSwitch,
        )
        val record = repaired.copy(eligibility = repaired.eligibility.continued())
        val linked = linkedSources(institutions.values)
        val rows = mutableMapOf<String, Judged?>()
        val open = decisionIds(db, DecisionState.WAITING) + decisionIds(db, DecisionState.PROBLEM)
        for (eventId in open) {
            val row = store.readDecision(db, eventId) as? DecisionLookup.Found ?: continue
            if (placeholder(row) != null) continue
            val old = row.decision
            val app = old.app
            // A bank that cannot be read is not known to have lost the app.
            fun lost(bank: InstitutionId) = app != null &&
                (!catalog.readOnly || bank in institutions) && Source(bank, app) !in linked

            val removed = old.eligible.isNotEmpty() && old.eligible.all(::lost)
            val cleared = old.copy(waitsFor = emptySet(), waitStamp = null)
            val anew = cleared.copy(attempts = 0, result = null, reasons = emptyList(), rules = emptyList())
            val next = when {
                // A bank that may have been on still has the app.
                removed && !old.uncertain.all(::lost) -> Judged(DecisionState.UNCERTAIN, anew)
                removed -> Judged(DecisionState.DONE, cleared.copy(reasons = listOf(Decision.SOURCE_REMOVED)))
                row.state == DecisionState.PROBLEM -> Judged(DecisionState.WAITING, anew)
                else -> Judged(DecisionState.WAITING, cleared)
            }
            if (next.state != row.state || next.decision != old) rows[eventId] = next
        }
        write(stored, Step(record, rows), repairs = store.unmadeSwitch)
    }

    override suspend fun sweep(): Boolean = orElse(false) {
        val rows = locked { db -> DecisionState.entries.flatMap { decisionIds(db, it) } }
        for (chunk in rows.chunked(CHUNK)) {
            val asked = locked { db ->
                val there = events.existing(chunk.toSet()) ?: return@locked false
                val gone = chunk.filter { it !in there && !linked(db, it) }
                if (gone.isNotEmpty()) store.writeDecisions(commit, gone.associateWith { null })
                true
            }
            if (!asked) return@orElse false
        }
        true
    }

    override suspend fun page(state: DecisionState, after: Long?, limit: Int): DecisionPage {
        require(limit > 0)
        return locked { db ->
            val found = decisionPage(db, state, after, limit + 1)
            val entries = found.take(limit).mapNotNull { it.second }
                .map { DecisionEntry(it, store.readDecision(db, it)) }
            DecisionPage(entries, found.getOrNull(limit - 1)?.first?.takeIf { found.size > limit })
        }
    }

    override suspend fun item(eventId: String): Item {
        var lifetimes = emptyList<String>()
        val alerts = locked { db ->
            lifetimes = recordOf(db)?.eligibility?.lifetimes.orEmpty()
            val component = component(db, setOf(eventId))
            (component.open + component.context + eventId).map {
                Alert(it, store.readDecision(db, it), transactions.linkedTo(db, it))
            }
        }
        // By the place in the event history, which is asked without the lock: a row that the owner made
        // before the walk has no position. A deleted event keeps the place of its row, and one without
        // either is taken for the oldest.
        val places = alerts.associate { alert ->
            val position = (alert.decision as? DecisionLookup.Found)?.decision?.position
            val found = (events.find(alert.eventId) as? EventLookup.Found)?.event
            alert.eventId to when {
                found != null -> lifetimes.lastIndex to found.seq
                position != null -> lifetimes.indexOf(position.lifetime) to position.seq
                else -> -1 to 0L
            }
        }
        val order = compareBy<Alert>({ places.getValue(it.eventId).first }, { places.getValue(it.eventId).second })
        return Item(alerts.sortedWith(order))
    }

    override suspend fun counterparts(proposal: Transaction): Counterparts =
        locked { transactions.counterpartsOf(it, proposal) }

    /** Whether an earlier post of this one is still to be decided, so that this one waits for it. */
    private suspend fun held(db: SQLiteDatabase, waiting: Waiting, decision: Decision): Boolean =
        decision.related.any {
            val earlier = store.readDecision(db, it) as? DecisionLookup.Found
            earlier?.state == DecisionState.WAITING && waiting.offered(earlier.decision)
        }

    /** [open] are the rows that await something and share a post, [context] the earlier posts they name. */
    private class Component(val open: Set<String>, val context: Set<String>)

    private suspend fun component(db: SQLiteDatabase, eventIds: Set<String>): Component {
        val states = listOf(DecisionState.TASK, DecisionState.WAITING, DecisionState.PROBLEM)
        val rows = states.flatMap { decisionIds(db, it) }.mapNotNull {
            val row = store.readDecision(db, it) as? DecisionLookup.Found ?: return@mapNotNull null
            if (placeholder(row) != null) return@mapNotNull null
            it to row.decision.related.toSet()
        }
        val named = eventIds.toMutableSet()
        rows.filter { it.first in eventIds }.forEach { named += it.second }
        val open = mutableSetOf<String>()
        do {
            val more = rows.filter { (id, earlier) -> id !in open && (id in named || earlier.any { it in named }) }
            for ((id, earlier) in more) {
                open += id
                named += id
                named += earlier
            }
        } while (more.isNotEmpty())
        return Component(open, named - open - eventIds)
    }

    /**
     * An item is acted on as it was shown: with a task among [eventIds], these are exactly its open ones. With
     * [asItem] and no task left, they can only be the one notification that is still uncertain.
     */
    private suspend fun requireWholeItems(db: SQLiteDatabase, eventIds: Set<String>, asItem: Boolean) {
        val tasks = eventIds.filterTo(mutableSetOf()) {
            (store.readDecision(db, it) as? DecisionLookup.Found)?.state == DecisionState.TASK
        }
        val asShown = when {
            tasks.isNotEmpty() -> component(db, tasks).open == eventIds
            !asItem -> true
            else -> eventIds.singleOrNull()?.let {
                (store.readDecision(db, it) as? DecisionLookup.Found)?.state == DecisionState.UNCERTAIN
            } == true
        }
        if (!asShown) throw ItemChangedException()
    }

    /** Ends the rows of [eventIds] that are in a state that [applies], in one commit. */
    private suspend fun finish(
        db: SQLiteDatabase,
        eventIds: Collection<String>,
        reason: String,
        applies: (DecisionState) -> Boolean,
    ) {
        val rows = mutableMapOf<String, Judged?>()
        for (eventId in eventIds) {
            val row = store.readDecision(db, eventId) as? DecisionLookup.Found ?: continue
            if (!applies(row.state)) continue
            val decision = row.decision.copy(
                reasons = row.decision.reasons + reason,
                waitsFor = emptySet(),
                waitStamp = null,
            )
            rows[eventId] = Judged(DecisionState.DONE, decision)
        }
        if (rows.isNotEmpty()) store.writeDecisions(commit, rows)
    }

    /**
     * What the open rows have to do with linked events: [of] gives, for each event that was compared, the rows
     * whose event is a version of it. Only the rows in [compared] were looked at: one that could not be read,
     * or was made meanwhile, is not among them.
     */
    private class Versions(val of: Map<String, Set<String>>, val compared: Set<String>)

    /**
     * Compares the [noted] events that the walk is not still to reach with those of the open rows: the same
     * notification and time, with no removal recorded in between. This also holds where the open keys do not,
     * after a removal or for a row that was lost. Null if the event history cannot be used.
     */
    private suspend fun versions(noted: List<StoredEvent>): Versions? {
        if (noted.isEmpty()) return Versions(emptyMap(), emptySet())
        val lifetime = (events.position() ?: return null).lifetime
        val passed = locked { db ->
            val record = recordOf(db) ?: return@locked emptyList()
            val from = record.eligibility.readFrom(record.cursor) ?: return@locked noted
            noted.filterNot { record.eligibility.later(EventPosition(lifetime, it.seq), from) }
        }
        if (passed.isEmpty()) return Versions(emptyMap(), emptySet())
        val apps = passed.mapTo(mutableSetOf()) { it.event.packageName }
        val states = listOf(DecisionState.WAITING, DecisionState.TASK, DecisionState.UNCERTAIN, DecisionState.PROBLEM)
        val open = mutableListOf<String>()
        for (chunk in locked { db -> states.flatMap { decisionIds(db, it) } }.chunked(CHUNK)) {
            locked { db ->
                for (eventId in chunk) {
                    val row = store.readDecision(db, eventId) as? DecisionLookup.Found ?: continue
                    val app = row.decision.app
                    if (placeholder(row) == null && (app == null || app in apps)) open += eventId
                }
            }
        }
        val of = passed.associate { it.event.id to mutableSetOf<String>() }
        val compared = mutableSetOf<String>()
        for (eventId in open) {
            val other = when (val found = events.find(eventId)) {
                is EventLookup.Found -> found.event
                EventLookup.Unavailable -> return null
                EventLookup.Missing, EventLookup.Unreadable -> continue
            }
            compared += eventId
            for (one in passed) {
                if (one.event.id == eventId || !sameVersion(one.event, other.event)) continue
                if (!(removedBetween(lifetime, one, other) ?: return null)) of.getValue(one.event.id) += eventId
            }
        }
        return Versions(of, compared)
    }

    private fun sameVersion(noted: CapturedEvent, other: CapturedEvent): Boolean =
        noted.type != EventType.REMOVED && !noted.isGroupSummary &&
            noted.packageName == other.packageName && noted.key == other.key &&
            post(noted).sharesTimestamp(post(other))

    private fun post(event: CapturedEvent) = Post(event.id, event.notificationWhen, event.postTime)

    /** Whether a removal of the notification was recorded between the two. Null if the history cannot be read. */
    private suspend fun removedBetween(lifetime: String, one: StoredEvent, other: StoredEvent): Boolean? {
        val last = maxOf(one.seq, other.seq)
        var from = EventPosition(lifetime, minOf(one.seq, other.seq))
        while (true) {
            val read = when (val read = events.after(from, CHUNK)) {
                EventRead.Unavailable -> return null
                // Of another history nothing can be compared.
                is EventRead.OtherLifetime -> return false
                is EventRead.Batch -> read
            }
            val removed = read.rows.any {
                val event = (it as? EventRow.Readable)?.stored?.event
                it.seq < last && event != null && event.type == EventType.REMOVED &&
                    event.packageName == one.event.packageName && event.key == one.event.key
            }
            if (removed) return true
            if (!read.more || read.end.seq >= last) return false
            from = read.end
        }
    }

    /**
     * Tells the open rows of a linked event, and takes it into the open keys if the walk recorded it nowhere,
     * so that its updates are known. Returns its place while the walk has still to pass it: keys and removals
     * are taken in insertion order.
     */
    private suspend fun takeUp(
        db: SQLiteDatabase,
        eventId: String,
        found: EventLookup,
        versions: Versions,
    ): EventPosition? {
        val stored = read(db) as? StoredProcessing.Stored ?: return null
        val record = stored.record
        if (pending(record, store.ready())) return null
        val event = (found as? EventLookup.Found)?.event
        if (event == null) {
            forget(db, eventId)
            return null
        }
        val lifetime = (events.position() ?: throw EventsUnavailableException()).lifetime
        val position = EventPosition(lifetime, event.seq)
        val from = record.eligibility.readFrom(record.cursor)
        if (from != null && record.eligibility.later(position, from)) return position
        // Not compared yet, as the walk had not passed it then.
        var told = versions.of[eventId] ?: return position
        var next = record
        val at = record.eligibility.atRecording(event.event.packageName, position)
        // Where a bank was or may have been on, the walk recorded it.
        if (at.eligible.isEmpty() && at.uncertain.isEmpty()) {
            val recorded = record.updates.recall(event.event)
            next = record.copy(updates = recorded.updates)
            // Of what the keys relate, only what was not compared: they do not know of every removal.
            told = told + recorded.related.filterNot { it in versions.compared }
        }
        val rows = mutableMapOf<String, Judged?>()
        store.tell(db, rows, (told - eventId).associateWith { setOf(eventId) })
        if (next == record && rows.isEmpty()) {
            forget(db, eventId)
        } else {
            store.writeProcessing(commit, stored, next, rows, taken = eventId)
        }
        return null
    }

    private suspend fun forget(db: SQLiteDatabase, eventId: String) {
        store.committed(db, commit, { eventId !in notedEvents(it) }) { db.removeNote(eventId) }
    }

    /**
     * A batch of the walk, which ends at [stop] at the latest. Null if there is nothing to read, so that a
     * search may go on.
     */
    private suspend fun follow(limit: Int, stop: EventPosition?): Walk? {
        var cursor: EventPosition? = null
        var from: EventPosition? = null
        var lifetimes = emptyList<String>()
        val early = locked { db ->
            val record = recordOf(db) ?: return@locked Walk.NOTHING
            if (pending(record, store.ready())) return@locked Walk.SWITCH_OPEN
            cursor = record.cursor
            from = record.eligibility.readFrom(record.cursor)
            lifetimes = record.eligibility.lifetimes
            null
        }
        if (early != null) return early
        val start = from ?: return null
        val read = events.after(start, limit).upTo(start, stop)
        if (read == EventRead.Unavailable) return Walk.UNAVAILABLE
        return locked { db ->
            val stored = read(db) as? StoredProcessing.Stored ?: return@locked Walk.NOTHING
            val record = stored.record
            if (pending(record, store.ready())) return@locked Walk.SWITCH_OPEN
            // Another walker or a switch was first: the batch is not the next one any more.
            if (record.cursor != cursor || record.eligibility.readFrom(record.cursor) != start) return@locked Walk.MORE
            when (read) {
                is EventRead.OtherLifetime -> {
                    // A switch noted a lifetime meanwhile: the one of this answer may be older than that.
                    if (record.eligibility.lifetimes != lifetimes) return@locked Walk.MORE
                    write(stored, Step(record.enteredLifetime(read.lifetime)))
                    Walk.MORE
                }

                is EventRead.Batch -> {
                    val seen = seen(read)
                    val rows = existing(db, seen)
                    val step = record.walked(seen, read.end, rows::getValue)
                    val written = step.rows.toMutableMap()
                    store.tell(db, written, step.related)
                    write(stored, Step(step.record, written))
                    val next = step.record
                    when {
                        read.more && next.eligibility.readFrom(next.cursor) != null -> Walk.MORE
                        read.rows.isEmpty() -> null
                        next.missed?.search != null -> Walk.MORE
                        else -> Walk.NOTHING
                    }
                }

                EventRead.Unavailable -> Walk.UNAVAILABLE
            }
        }
    }

    /** Cut after [stop], if the batch that was read from [start] goes past it. */
    private fun EventRead.upTo(start: EventPosition, stop: EventPosition?): EventRead {
        if (this !is EventRead.Batch || stop == null || stop.lifetime != end.lifetime) return this
        if (start.lifetime != stop.lifetime || start.seq >= stop.seq || end.seq <= stop.seq) return this
        return EventRead.Batch(rows.filter { it.seq <= stop.seq }, stop, more = true)
    }

    /** A batch of the search for missed events, if one was asked for. */
    private suspend fun search(limit: Int): Walk {
        val from = locked { recordOf(it)?.missed?.search } ?: return Walk.NOTHING
        val read = events.after(from, limit)
        if (read == EventRead.Unavailable) return Walk.UNAVAILABLE
        return locked { db ->
            val stored = read(db) as? StoredProcessing.Stored ?: return@locked Walk.NOTHING
            if (stored.record.missed?.search != from) return@locked Walk.MORE
            val step = if (read is EventRead.Batch) {
                val seen = seen(read)
                val rows = existing(db, seen)
                val catalog = store.ready()
                val linked = linkedSources(catalog.catalog.institutions.values)
                stored.record.searched(seen, read.end, read.more, linked, rows::getValue, !catalog.readOnly)
            } else {
                // The history was cleared, so there is nothing left to find.
                Step(stored.record.copy(missed = null))
            }
            write(stored, step)
            if (step.record.missed?.search == null) Walk.NOTHING else Walk.MORE
        }
    }

    /** The unreadable events: those of the gaps, and those whose gap went, with damaged settings or a lifetime. */
    private suspend fun repair(): Boolean {
        val candidates = locked { db ->
            val gaps = recordOf(db)?.gaps ?: return@locked emptyMap()
            val positions = mutableMapOf<EventPosition, String?>()
            for (id in decisionIds(db, DecisionState.PROBLEM)) {
                placeholder(store.readDecision(db, id))?.position?.let { positions[it] = id }
            }
            for (gap in gaps) positions[gap.position] = gap.eventId ?: positions[gap.position]
            positions
        }
        val found = candidates.map { (position, id) ->
            val seen = when (val read = events.after(position.copy(seq = position.seq - 1), 1)) {
                EventRead.Unavailable -> return false
                is EventRead.OtherLifetime -> null
                is EventRead.Batch -> seen(read).firstOrNull { it.position == position }
            }
            Triple(position, id, seen)
        }
        if (found.isEmpty()) return true
        locked { db ->
            val stored = read(db) as? StoredProcessing.Stored ?: return@locked
            val linked = linkedSources(store.ready().catalog.institutions.values)
            var record = stored.record
            val rows = mutableMapOf<String, Judged?>()
            for ((position, known, one) in found) {
                val id = one?.eventId ?: known
                val row = id?.let { existingOf(store.readDecision(db, it)) }
                // Another attempt may have dealt with it meanwhile.
                if (record.gaps.none { it.position == position } && row != Existing.UNREAD) continue
                val step = record.repaired(position, known, one, linked) { checkNotNull(row) }
                record = step.record
                rows += step.rows
                store.tell(db, rows, step.related)
            }
            write(stored, Step(record, rows))
        }
        return true
    }

    /**
     * The place of the newest row that the walk made in this lifetime: all up to it was looked at. The lock
     * is given back between chunks of the rows, which are [newest] first.
     */
    private suspend fun provenBoundary(newest: List<String>, lifetime: String): EventPosition? {
        for (chunk in newest.chunked(CHUNK)) {
            val found = locked { db ->
                chunk.firstNotNullOfOrNull { eventId ->
                    (store.readDecision(db, eventId) as? DecisionLookup.Found)?.decision
                        ?.takeIf { it.byWalk && it.position?.lifetime == lifetime }
                        ?.position
                }
            }
            if (found != null) return found
        }
        return null
    }

    private suspend fun changeRecord(change: (ProcessingRecord) -> ProcessingRecord) = locked { db ->
        val stored = read(db) as? StoredProcessing.Stored ?: return@locked
        val next = change(stored.record)
        if (next != stored.record) store.writeProcessing(commit, stored, next)
        Unit
    }

    private suspend fun write(stored: StoredProcessing.Stored, step: Step, repairs: Boolean = false) {
        if (step.record != stored.record || step.rows.isNotEmpty() || repairs) {
            store.writeProcessing(commit, stored, step.record, step.rows, repairs)
        }
    }

    /** What is shown follows what is read, so that damage found only now can be reset. */
    private suspend fun read(db: SQLiteDatabase): StoredProcessing = store.readProcessing(db).also {
        store.publishRead(db, it)
    }

    private suspend fun recordOf(db: SQLiteDatabase): ProcessingRecord? =
        (read(db) as? StoredProcessing.Stored)?.record

    private fun pending(record: ProcessingRecord, catalog: FinanceState.Ready): Boolean =
        store.unmadeSwitch || record.switchPending(catalog.catalog.institutions.values, !catalog.readOnly)

    private fun seen(batch: EventRead.Batch): List<Seen> = batch.rows.map { row ->
        val position = EventPosition(batch.end.lifetime, row.seq)
        when (row) {
            is EventRow.Readable -> Seen(position, row.stored.event.id, row.stored.event)
            is EventRow.Unreadable -> Seen(position, row.id, null)
        }
    }

    private suspend fun existing(db: SQLiteDatabase, seen: List<Seen>): Map<String, Existing> =
        seen.mapNotNull { it.eventId }.associateWith { existingOf(store.readDecision(db, it)) }

    private fun existingOf(row: DecisionLookup): Existing = when {
        row == DecisionLookup.Missing -> Existing.NONE
        placeholder(row) != null -> Existing.UNREAD
        row is DecisionLookup.Found && row.state == DecisionState.DONE -> Existing.DONE
        else -> Existing.DECIDED
    }

    /** The row if it only stands for an event that could not be read. */
    private fun placeholder(row: DecisionLookup): Decision? = (row as? DecisionLookup.Found)
        ?.takeIf { it.state == DecisionState.PROBLEM }
        ?.decision
        ?.takeIf { Decision.UNREADABLE_EVENT in it.reasons }

    private suspend fun <T> locked(block: suspend (SQLiteDatabase) -> T): T = store.locked {
        store.ready()
        store.outageOnKeyFailure { block(store.database()) }
    }

    /** For what must not throw: a failure of any storage is [failed]. */
    private suspend fun <T> orElse(failed: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        failed
    }
}

/**
 * Reads [databaseFile] as it is: creates and upgrades nothing and needs no key. A commit that the process
 * died in leaves a journal that only a writer can roll back, so a failed read is tried once more as one.
 */
internal suspend fun optIn(databaseFile: File, io: CoroutineDispatcher = Dispatchers.IO): OptIn = withContext(io) {
    if (!databaseFile.exists()) return@withContext OptIn.NO
    for (access in intArrayOf(SQLiteDatabase.OPEN_READONLY, SQLiteDatabase.OPEN_READWRITE)) {
        try {
            val flags = access or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            // The default error handler would delete a corrupt database.
            val keep = DatabaseErrorHandler { }
            SQLiteDatabase.openDatabase(databaseFile.path, null, flags, keep).use { db ->
                val recorded = db.version >= PROCESSING_VERSION &&
                    DatabaseUtils.longForQuery(db, "SELECT EXISTS(SELECT 1 FROM processing)", null) > 0
                return@withContext if (recorded) OptIn.YES else OptIn.NO
            }
        } catch (_: Exception) {
        }
    }
    OptIn.UNKNOWN
}
