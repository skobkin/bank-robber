package skobkin.bankrobber.storage

import android.database.DatabaseErrorHandler
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.Existing
import skobkin.bankrobber.processing.Judged
import skobkin.bankrobber.processing.ProcessingRecord
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.processing.Seen
import skobkin.bankrobber.processing.Step
import skobkin.bankrobber.processing.enteredLifetime
import skobkin.bankrobber.processing.linkedSources
import skobkin.bankrobber.processing.repaired
import skobkin.bankrobber.processing.resetRecord
import skobkin.bankrobber.processing.searched
import skobkin.bankrobber.processing.switchPending
import skobkin.bankrobber.processing.switched
import skobkin.bankrobber.processing.walked
import java.io.File

/** The first version of the database that has the tables of processing. */
private const val PROCESSING_VERSION = 4

/**
 * The record of background processing and the decisions about events, on the database of the
 * [FinanceStore]. Positions are read from [events] under the lock of the store or before it is taken,
 * never the other way round.
 */
class SqliteProcessingRepository internal constructor(
    private val store: FinanceStore,
    private val events: EventRepository,
    private val now: () -> Long = System::currentTimeMillis,
    private val commit: (SQLiteDatabase, () -> Unit) -> Unit = store::transaction,
) : ProcessingRepository {
    override val state: StateFlow<ProcessingState> = store.processing

    override suspend fun open() = store.open()

    // Not cancellable as a whole, as a change of the catalog is not.
    override suspend fun change(transform: (ProcessingSettings) -> ProcessingSettings) = withContext(NonCancellable) {
        val position = events.position()
        val before = position ?: events.lastKnown()
        locked { db ->
            val institutions = store.ready().catalog.institutions.values
            val found = when (val stored = read(db)) {
                is StoredProcessing.Damaged -> throw DamagedProcessingException()
                StoredProcessing.None -> StoredProcessing.Stored(stored.revision, ProcessingRecord())
                is StoredProcessing.Stored -> stored
            }
            val stored = store.completeSwitch(commit, events, found)
            val record = stored.record
            val old = record.eligibility.settings
            val settings = transform(old)
            val turnsOn = (settings.sources(institutions) - old.sources(institutions)).isNotEmpty()
            if (turnsOn && (position == null || record.eligibility.open)) throw EventsUnavailableException()
            val next = record.switched(settings, institutions, before)
            if (next != record) {
                store.completeSwitch(commit, events, store.writeProcessing(commit, stored, next))
            }
        }
    }

    override suspend fun completeSwitch(): Boolean = orElse(false) {
        locked { db ->
            val found = read(db) as? StoredProcessing.Stored ?: return@locked true
            var stored = store.completeSwitch(commit, events, found)
            val catalog = store.ready()
            val institutions = catalog.catalog.institutions.values
            // A link that no position could be named for has no span yet.
            if (!stored.record.eligibility.open && pending(stored.record, catalog)) {
                val position = events.position()
                if (position != null) {
                    val begun = stored.record.switched(stored.record.eligibility.settings, institutions, position)
                    val next = begun.copy(eligibility = begun.eligibility.complete(position))
                    stored = store.writeProcessing(commit, stored, next)
                }
            }
            !pending(stored.record, catalog)
        }
    }

    override suspend fun walk(limit: Int): Walk {
        require(limit > 0)
        return orElse(Walk.UNAVAILABLE) { follow(limit) ?: search(limit) }
    }

    override suspend fun decision(eventId: String): DecisionLookup = locked { store.readDecision(it, eventId) }

    override suspend fun retryUnreadable(): Boolean = orElse(false) { repair() }

    override suspend fun resetToOff() = locked { db ->
        val stored = read(db) as? StoredProcessing.Damaged ?: return@locked
        val position = events.position() ?: throw EventsUnavailableException()
        val institutions = store.ready().catalog.institutions.values
        val record = resetRecord(institutions, provenBoundary(db, position.lifetime), position, now())
        store.writeProcessing(commit, stored, record)
        Unit
    }

    override suspend fun lookForMissed() = changeRecord { record ->
        val missed = record.missed?.takeIf { it.search == null } ?: return@changeRecord record
        record.copy(missed = missed.copy(search = EventPosition(missed.until.lifetime, 0)))
    }

    override suspend fun ignoreMissed() = changeRecord { it.copy(missed = null) }

    /** A batch of the walk. Null if there is nothing to read, so that a search may go on. */
    private suspend fun follow(limit: Int): Walk? {
        var cursor: EventPosition? = null
        var from: EventPosition? = null
        val early = locked { db ->
            val record = recordOf(db) ?: return@locked Walk.NOTHING
            if (pending(record, store.ready())) return@locked Walk.SWITCH_OPEN
            cursor = record.cursor
            from = record.eligibility.readFrom(record.cursor)
            null
        }
        if (early != null) return early
        val start = from ?: return null
        val read = events.after(start, limit)
        if (read == EventRead.Unavailable) return Walk.UNAVAILABLE
        return locked { db ->
            val stored = read(db) as? StoredProcessing.Stored ?: return@locked Walk.NOTHING
            val record = stored.record
            if (pending(record, store.ready())) return@locked Walk.SWITCH_OPEN
            // Another walker or a switch was first: the batch is not the next one any more.
            if (record.cursor != cursor || record.eligibility.readFrom(record.cursor) != start) return@locked Walk.MORE
            when (read) {
                is EventRead.OtherLifetime -> {
                    write(stored, Step(record.enteredLifetime(read.lifetime)))
                    Walk.MORE
                }

                is EventRead.Batch -> {
                    val seen = seen(read)
                    val rows = existing(db, seen)
                    val step = record.walked(seen, read.end, rows::getValue)
                    write(stored, step)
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
                val linked = linkedSources(store.ready().catalog.institutions.values)
                stored.record.searched(seen, read.end, read.more, linked, rows::getValue)
            } else {
                // The history was cleared, so there is nothing left to find.
                Step(stored.record.copy(missed = null))
            }
            write(stored, step)
            if (step.record.missed == null) Walk.NOTHING else Walk.MORE
        }
    }

    /** The unreadable events: those of the gaps, and those whose gap went with damaged settings. */
    private suspend fun repair(): Boolean {
        val positions = locked { db ->
            val gaps = recordOf(db)?.gaps?.map { it.position } ?: return@locked emptyList()
            val rows = decisionIds(db, DecisionState.PROBLEM).mapNotNull { placeholder(store.readDecision(db, it)) }
            (gaps + rows.mapNotNull { it.position }).distinct()
        }
        val found = positions.map { position ->
            when (val read = events.after(position.copy(seq = position.seq - 1), 1)) {
                EventRead.Unavailable -> return false
                is EventRead.OtherLifetime -> position to null
                is EventRead.Batch -> position to seen(read).firstOrNull { it.position == position }
            }
        }
        if (found.isEmpty()) return true
        locked { db ->
            val stored = read(db) as? StoredProcessing.Stored ?: return@locked
            val linked = linkedSources(store.ready().catalog.institutions.values)
            var record = stored.record
            val rows = mutableMapOf<String, Judged?>()
            for ((position, one) in found) {
                val id = one?.eventId
                val row = id?.let { existingOf(store.readDecision(db, it)) }
                // Another attempt may have dealt with it meanwhile.
                if (record.gaps.none { it.position == position } && row != Existing.UNREAD) continue
                val step = record.repaired(position, one, linked) { checkNotNull(row) }
                record = step.record
                rows += step.rows
            }
            write(stored, Step(record, rows))
        }
        return true
    }

    /** The place of the newest row that the walk made in this lifetime: all up to it was looked at. */
    private suspend fun provenBoundary(db: SQLiteDatabase, lifetime: String): EventPosition? {
        for (eventId in decisionIds(db)) {
            val decision = (store.readDecision(db, eventId) as? DecisionLookup.Found)?.decision ?: continue
            if (decision.byWalk && decision.position?.lifetime == lifetime) return decision.position
        }
        return null
    }

    private suspend fun changeRecord(change: (ProcessingRecord) -> ProcessingRecord) = locked { db ->
        val stored = read(db) as? StoredProcessing.Stored ?: return@locked
        val next = change(stored.record)
        if (next != stored.record) store.writeProcessing(commit, stored, next)
        Unit
    }

    private suspend fun write(stored: StoredProcessing.Stored, step: Step) {
        if (step.record != stored.record || step.rows.isNotEmpty()) {
            store.writeProcessing(commit, stored, step.record, step.rows)
        }
    }

    /** Damage found only now is published, so that the reset can be offered. */
    private suspend fun read(db: SQLiteDatabase): StoredProcessing = store.readProcessing(db).also {
        if (it is StoredProcessing.Damaged) store.publishProcessing(db, it)
    }

    private suspend fun recordOf(db: SQLiteDatabase): ProcessingRecord? =
        (read(db) as? StoredProcessing.Stored)?.record

    /** What is switched on differs from the spans. With records missing, the catalog cannot tell that. */
    private fun pending(record: ProcessingRecord, catalog: FinanceState.Ready): Boolean =
        record.eligibility.open ||
            (!catalog.readOnly && record.switchPending(catalog.catalog.institutions.values))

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

/** Reads [databaseFile] as it is: creates and upgrades nothing and needs no key. */
internal suspend fun optIn(databaseFile: File, io: CoroutineDispatcher = Dispatchers.IO): OptIn = withContext(io) {
    if (!databaseFile.exists()) return@withContext OptIn.NO
    try {
        val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        // The default error handler would delete a corrupt database.
        val keep = DatabaseErrorHandler { }
        SQLiteDatabase.openDatabase(databaseFile.path, null, flags, keep).use { db ->
            val recorded = db.version >= PROCESSING_VERSION &&
                DatabaseUtils.longForQuery(db, "SELECT EXISTS(SELECT 1 FROM processing)", null) > 0
            if (recorded) OptIn.YES else OptIn.NO
        }
    } catch (_: Exception) {
        OptIn.UNKNOWN
    }
}
