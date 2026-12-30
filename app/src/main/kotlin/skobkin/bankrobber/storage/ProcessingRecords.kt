package skobkin.bankrobber.storage

import android.content.ContentValues
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOutOfMemoryException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.Judged
import skobkin.bankrobber.processing.ProcessingRecord
import skobkin.bankrobber.processing.knowing
import javax.crypto.AEADBadTagException

/*
 * The tables of background processing, for the repositories that write them. Everything here runs
 * under the lock of the FinanceStore.
 */

private const val PROCESSING = "processing"
private const val DECISIONS = "event_decisions"
private const val UNMADE = "unmade_switch"
private const val NOTES = "manual_events"

/** The one that SQLite makes for the primary key. */
private const val NOTES_INDEX = "sqlite_autoindex_manual_events_1"

/** The ID of the only row of `processing`, also in what its payload is authenticated with. */
private const val RECORD_ID = "1"

/** A later version may add fields and codes; a decision must stay readable then. */
private val lenient = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

internal sealed interface StoredProcessing {
    /** What the next write counts on from. */
    val revision: Long

    data object None : StoredProcessing {
        override val revision = 0L
    }

    class Damaged(override val revision: Long) : StoredProcessing

    class Stored(override val revision: Long, val record: ProcessingRecord) : StoredProcessing
}

/**
 * What the columns of the current row give. A cell may hold anything, so a failure here is the row's own
 * and gives null.
 */
private inline fun <T> cells(read: () -> T): T? = try {
    read()
} catch (_: RuntimeException) {
    null
}

/** A row too damaged or large to be fetched gives null; other failures of the query are thrown. */
private inline fun <T> ofItsRow(query: () -> T): T? = try {
    query()
} catch (e: RuntimeException) {
    if (isOfOneRow(e)) null else throw e
}

/** A failure of the key or of the database is thrown: it says nothing about the record. */
internal suspend fun FinanceStore.readProcessing(db: SQLiteDatabase): StoredProcessing {
    var revision = 0L
    val payload = ofItsRow {
        db.query(PROCESSING, arrayOf("revision", "payload"), "id = $RECORD_ID", null, null, null, null).use {
            if (!it.moveToFirst()) return StoredProcessing.None
            cells {
                revision = it.getLong(0)
                it.getBlob(1)
            }
        }
    } ?: return StoredProcessing.Damaged(revision)
    val plaintext = try {
        decrypt(payload, RecordPurpose.PROCESSING, RECORD_ID)
    } catch (_: AEADBadTagException) {
        return StoredProcessing.Damaged(revision)
    } catch (_: IllegalArgumentException) {
        return StoredProcessing.Damaged(revision)
    }
    return try {
        // Strict: an unknown field would be dropped by the next change.
        val record = Json.decodeFromString(ProcessingRecord.serializer(), plaintext.toString(Charsets.UTF_8))
        StoredProcessing.Stored(revision, record)
    } catch (_: Exception) {
        StoredProcessing.Damaged(revision)
    }
}

internal suspend fun FinanceStore.readDecision(db: SQLiteDatabase, eventId: String): DecisionLookup {
    var state: String? = null
    var revision = 0L
    val payload = ofItsRow {
        val columns = arrayOf("state", "revision", "payload")
        db.query(DECISIONS, columns, "event_id = ?", arrayOf(eventId), null, null, null).use {
            if (!it.moveToFirst()) return DecisionLookup.Missing
            cells {
                state = it.getString(0)
                revision = it.getLong(1)
                it.getBlob(2)
            }
        }
    }
    val known = DecisionState.entries.find { it.name == state }
    if (payload == null || known == null) return DecisionLookup.Unreadable
    val plaintext = try {
        decrypt(payload, RecordPurpose.DECISION, eventId)
    } catch (_: AEADBadTagException) {
        return DecisionLookup.Unreadable
    } catch (_: IllegalArgumentException) {
        return DecisionLookup.Unreadable
    }
    return try {
        val decision = lenient.decodeFromString(Decision.serializer(), plaintext.toString(Charsets.UTF_8))
        DecisionLookup.Found(known, revision, decision)
    } catch (_: Exception) {
        DecisionLookup.Unreadable
    }
}

/** The event IDs of all decision rows in [state], or of all rows, the newest row first. */
internal fun decisionIds(db: SQLiteDatabase, state: DecisionState? = null): List<String> {
    val selection = state?.let { "state = '${it.name}'" }
    return db.query(DECISIONS, arrayOf("event_id"), selection, null, null, null, "rowid DESC").use {
        buildList { while (it.moveToNext()) cells { it.getString(0) }?.let(::add) }
    }
}

internal fun decisionCounts(db: SQLiteDatabase): Map<DecisionState, Int> =
    db.rawQuery("SELECT state, COUNT(*) FROM $DECISIONS GROUP BY state", null).use {
        buildMap {
            while (it.moveToNext()) {
                // A damaged value stands between the rows of its group: it is left out.
                val name = cells { it.getString(0) }
                val state = DecisionState.entries.find { entry -> entry.name == name } ?: continue
                put(state, (get(state) ?: 0) + it.getInt(1))
            }
        }
    }

/**
 * Puts a row that cannot be read under the problems, where it can be marked as handled. Its payload is left
 * as it is. A failure is passed over: the row stays blocked where it is.
 */
internal fun FinanceStore.block(db: SQLiteDatabase, eventId: String) {
    try {
        val values = ContentValues().apply { put("state", DecisionState.PROBLEM.name) }
        transaction(db) { db.update(DECISIONS, values, "event_id = ? AND state = 'WAITING'", arrayOf(eventId)) }
        publishCounts(db)
        changed()
    } catch (_: SQLiteException) {
    }
}

/**
 * The event IDs of the rows in [state] with their row numbers, newest first, those before [before]. An ID that
 * cannot be read is null: its row still counts, so that a page does not look like the last one.
 */
internal fun decisionPage(db: SQLiteDatabase, state: DecisionState, before: Long?, limit: Int): List<Pair<Long, String?>> {
    val selection = "state = '${state.name}'" + before?.let { " AND rowid < $it" }.orEmpty()
    val columns = arrayOf("rowid", "event_id")
    return db.query(DECISIONS, columns, selection, null, null, null, "rowid DESC", "$limit").use {
        buildList { while (it.moveToNext()) add(it.getLong(0) to cells { it.getString(1) }) }
    }
}

/** The rows that wait, the oldest first, each with its revision, which every write of it raises. */
internal fun waitingRows(db: SQLiteDatabase): List<Pair<String, Long>> {
    val selection = "state = '${DecisionState.WAITING.name}'"
    val columns = arrayOf("event_id", "revision")
    return db.query(DECISIONS, columns, selection, null, null, null, "rowid").use {
        buildList {
            while (it.moveToNext()) {
                // Of a damaged row the index still gives the state, while its cells read as NULL.
                val eventId: String = cells { it.getString(0) } ?: continue
                add(eventId to (cells { it.getLong(1) } ?: continue))
            }
        }
    }
}

/** Ends every uncertain row by its state alone: no payload is read or written. */
internal suspend fun FinanceStore.finishUncertain(commit: (SQLiteDatabase, () -> Unit) -> Unit) {
    val db = database()
    val uncertain = "state = '${DecisionState.UNCERTAIN.name}'"
    if (decisionCounts(db)[DecisionState.UNCERTAIN] == null) return
    val arrived: suspend (SQLiteDatabase) -> Boolean = { decisionCounts(it)[DecisionState.UNCERTAIN] == null }
    val published = committed(db, commit, arrived) {
        db.execSQL("UPDATE $DECISIONS SET state = '${DecisionState.DONE.name}', revision = revision + 1 WHERE $uncertain")
    }
    if (published) {
        publishCounts(db)
        changed()
    }
}

/** The record row, encrypted. */
internal suspend fun FinanceStore.sealedRecord(
    db: SQLiteDatabase,
    revision: Long,
    record: ProcessingRecord,
): ContentValues {
    val values = ContentValues().apply {
        put("id", RECORD_ID.toInt())
        put("revision", revision)
    }
    val json = LosslessJson.encode(ProcessingRecord.serializer(), record).toByteArray(Charsets.UTF_8)
    seal(db) { values.put("payload", keystore { it.encrypt(json, RecordPurpose.PROCESSING, RECORD_ID) }) }
    return values
}

internal fun SQLiteDatabase.putRecord(values: ContentValues) {
    insertWithOnConflict(PROCESSING, null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

/** A failure to read is a yes: a switch that may not have been made is taken for one. */
internal fun readUnmadeSwitch(db: SQLiteDatabase): Boolean = try {
    DatabaseUtils.queryNumEntries(db, UNMADE) > 0
} catch (_: SQLiteException) {
    true
}

/**
 * Whether the table of the mark can be read. To be asked before the transaction that writes the mark: once a
 * damaged page was met inside of one, SQLite refuses everything that follows in it.
 */
internal fun markReadable(db: SQLiteDatabase): Boolean = readable { DatabaseUtils.queryNumEntries(db, UNMADE) }

/** A failure that may pass is thrown: it says nothing about the table, which would be put aside for good. */
private fun readable(look: () -> Unit): Boolean = writing {
    try {
        look()
        true
    } catch (e: SQLiteException) {
        val passing = e is SQLiteOutOfMemoryException || e is SQLiteCantOpenDatabaseException
        if (passing || e.failsToWrite()) throw e
        false
    }
}

/** [readable] as [markReadable] said. A table that is not must not keep the catalog from changing: it is made anew. */
internal fun SQLiteDatabase.putUnmadeSwitch(readable: Boolean) {
    if (!readable) replaceUnmadeSwitch()
    val values = ContentValues().apply { put("id", 1) }
    insertWithOnConflict(UNMADE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

/** [readable] as for [putUnmadeSwitch]. */
internal fun SQLiteDatabase.removeUnmadeSwitch(readable: Boolean) {
    if (readable) delete(UNMADE, null, null) else replaceUnmadeSwitch()
}

private fun SQLiteDatabase.replaceUnmadeSwitch() {
    putAside(UNMADE)
    execSQL(FinanceDatabase.CREATE_UNMADE_SWITCH)
}

/**
 * Gives a damaged [table], if it is there at all, another name for good: SQLite refuses to drop one whose
 * pages it cannot read, while a new name is written without looking at them.
 */
private fun SQLiteDatabase.putAside(table: String) {
    fun tables(condition: String) =
        DatabaseUtils.longForQuery(this, "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND $condition", null)

    if (tables("name = '$table'") == 0L) return
    execSQL("ALTER TABLE $table RENAME TO damaged_${table}_${tables("name LIKE 'damaged_${table}_%'")}")
}

/**
 * The events that the owner linked and that the walk has still to take into account, null for an ID that
 * cannot be read.
 */
internal fun notedEvents(db: SQLiteDatabase): List<String?> =
    noteIds(db, "SELECT event_id FROM $NOTES ORDER BY rowid")

private fun noteIds(db: SQLiteDatabase, query: String): List<String?> = db.rawQuery(query, null).use {
    buildList { while (it.moveToNext()) add(cells { it.getString(0) }) }
}

/**
 * The [ids] of [notedEvents], as far as they can be read, and whether the table and its index are [readable].
 * To be looked at before a transaction, for the reason that [markReadable] gives.
 */
internal class Notes(private val ids: List<String?>, private val readable: Boolean) {
    val known: List<String> = ids.filterNotNull()

    /** Nothing of the table is damaged as far as can be seen. */
    val sound: Boolean get() = readable && null !in ids

    /** Adds [eventIds]. Damage to the notes must not keep the owner from saving. */
    fun add(db: SQLiteDatabase, eventIds: Collection<String>) =
        if (readable) db.insertNotes(eventIds) else db.rewriteNotes(known + eventIds, false)

    /** Writes the table anew with the readable IDs. */
    fun renew(db: SQLiteDatabase) = db.rewriteNotes(known, readable)
}

/** The index has every ID too, and is read without the table: it stands in for a damaged one. */
internal fun lookAtNotes(db: SQLiteDatabase): Notes {
    var rows = emptyList<String?>()
    var entries = emptyList<String?>()
    val table = readable { rows = notedEvents(db) }
    val index = readable {
        entries = noteIds(db, "SELECT event_id FROM $NOTES INDEXED BY $NOTES_INDEX WHERE event_id > ''")
    }
    return Notes(if (table) rows else entries, table && index)
}

internal fun anyNotedEvent(db: SQLiteDatabase): Boolean =
    DatabaseUtils.longForQuery(db, "SELECT EXISTS(SELECT 1 FROM $NOTES)", null) > 0

private fun SQLiteDatabase.insertNotes(eventIds: Collection<String>) {
    for (eventId in eventIds) {
        val values = ContentValues().apply { put("event_id", eventId) }
        insertWithOnConflict(NOTES, null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }
}

internal fun SQLiteDatabase.removeNote(eventId: String) {
    // A damaged record may still be listed under an ID that its index does not have.
    if (delete(NOTES, "event_id = ?", arrayOf(eventId)) > 0) return
    val noted = notedEvents(this)
    if (eventId in noted) rewriteNotes(noted.filterNotNull() - eventId, true)
}

/**
 * Writes the table anew with [kept]. The row of a damaged record may not match its index entry, so that
 * deleting it fails, finds nothing or leaves the entry to be counted.
 */
private fun SQLiteDatabase.rewriteNotes(kept: Collection<String>, readable: Boolean) {
    if (readable) execSQL("DROP TABLE $NOTES") else putAside(NOTES)
    execSQL(FinanceDatabase.CREATE_MANUAL_EVENTS)
    insertNotes(kept)
}

/**
 * Writes [record] over [old] together with the decision [rows], a null one being removed, in one
 * commit. With [repairs] the record makes up for an unmade switch, whose mark goes with the same commit, and
 * so does the note of the event [taken] into account. Publishes what is stored then.
 */
internal suspend fun FinanceStore.writeProcessing(
    commit: (SQLiteDatabase, () -> Unit) -> Unit,
    old: StoredProcessing,
    record: ProcessingRecord,
    rows: Map<String, Judged?> = emptyMap(),
    repairs: Boolean = false,
    taken: String? = null,
): StoredProcessing.Stored {
    val db = database()
    val next = StoredProcessing.Stored(old.revision + 1, record)
    val values = sealedRecord(db, next.revision, record)
    val sealed = sealedDecisions(db, rows)
    val arrived: suspend (SQLiteDatabase) -> Boolean = {
        val stored = readProcessing(it)
        stored is StoredProcessing.Stored && stored.revision == next.revision
    }
    val markReadable = !repairs || markReadable(db)
    val published = committed(db, commit, arrived) {
        db.putRecord(values)
        for ((eventId, row) in sealed) db.putDecision(eventId, row)
        if (repairs) db.removeUnmadeSwitch(markReadable)
        taken?.let { db.removeNote(it) }
    }
    if (published) {
        if (repairs) committedUnmadeSwitch(false)
        publishProcessing(db, next)
        if (rows.isNotEmpty()) changed()
    }
    return next
}

/** The rows of [rows], encrypted; a null one is to be removed. */
internal suspend fun FinanceStore.sealedDecisions(
    db: SQLiteDatabase,
    rows: Map<String, Judged?>,
): Map<String, ContentValues?> {
    val sealed = mutableMapOf<String, ContentValues?>()
    if (rows.isNotEmpty()) {
        seal(db) { cipher ->
            for ((eventId, judged) in rows) {
                sealed[eventId] = judged?.let {
                    val json = LosslessJson.encode(Decision.serializer(), it.decision).toByteArray(Charsets.UTF_8)
                    ContentValues().apply {
                        put("state", it.state.name)
                        put("payload", keystore { cipher.encrypt(json, RecordPurpose.DECISION, eventId) })
                    }
                }
            }
        }
    }
    return sealed
}

/**
 * Writes decision [rows] without the record, together with what [also] writes. A commit that failed
 * arrived if the rows read as written.
 */
internal suspend fun FinanceStore.writeDecisions(
    commit: (SQLiteDatabase, () -> Unit) -> Unit,
    rows: Map<String, Judged?>,
    also: (SQLiteDatabase) -> Unit = {},
) {
    val db = database()
    val sealed = sealedDecisions(db, rows)
    val arrived: suspend (SQLiteDatabase) -> Boolean = {
        rows.all { (eventId, judged) ->
            val stored = readDecision(it, eventId)
            if (judged == null) {
                stored == DecisionLookup.Missing
            } else {
                stored is DecisionLookup.Found && stored.state == judged.state && stored.decision == judged.decision
            }
        }
    }
    val published = committed(db, commit, arrived) {
        also(db)
        for ((eventId, row) in sealed) db.putDecision(eventId, row)
    }
    if (published) {
        publishCounts(db)
        changed()
    }
}

/** Whether processing was ever set up, so that the owner's work is noted. A failed look is not a no. */
internal fun processingExists(db: SQLiteDatabase): Boolean = try {
    DatabaseUtils.longForQuery(db, "SELECT EXISTS(SELECT 1 FROM $PROCESSING)", null) > 0
} catch (_: SQLiteException) {
    true
}

/**
 * [rows] say that the owner linked events: they are done, whatever stood there before. [unwalked] are those
 * of them that the walk may not have recorded, to be noted in the same commit: all but those whose row the
 * walk made, or that the owner linked before.
 */
internal class Owned(val rows: Map<String, Judged?> = emptyMap(), val unwalked: List<String> = emptyList())

/** Empty while processing was never set up. */
internal suspend fun FinanceStore.ownerRows(db: SQLiteDatabase, eventIds: Collection<String>): Owned {
    if (eventIds.isEmpty() || !processingExists(db)) return Owned()
    val unwalked = mutableListOf<String>()
    val rows = mutableMapOf<String, Judged?>()
    val related = mutableMapOf<String, MutableSet<String>>()
    for (eventId in eventIds) {
        val found = (readDecision(db, eventId) as? DecisionLookup.Found)?.decision
        if (found == null || !found.byWalk && found.result != Decision.OWNER) unwalked += eventId
        val old = found ?: Decision()
        val done = old.copy(result = Decision.OWNER, waitsFor = emptySet(), waitStamp = null)
        rows[eventId] = Judged(DecisionState.DONE, done)
        old.related.filter { it !in eventIds }.forEach { related.getOrPut(it) { mutableSetOf() } += eventId }
    }
    tell(db, rows, related)
    return Owned(rows, unwalked)
}

/**
 * Adds to [rows], which are to be written, those that have to learn of a done event in [related]. A row
 * that is not among them is read.
 */
internal suspend fun FinanceStore.tell(
    db: SQLiteDatabase,
    rows: MutableMap<String, Judged?>,
    related: Map<String, Set<String>>,
) {
    for ((eventId, done) in related) {
        val row = if (eventId in rows) {
            rows[eventId]
        } else {
            (readDecision(db, eventId) as? DecisionLookup.Found)?.let { Judged(it.state, it.decision) }
        } ?: continue
        val knowing = done.fold(row) { known, id -> known.knowing(id) ?: known }
        if (knowing != row) rows[eventId] = knowing
    }
}

/** A row that is there is updated in place: the order of the rows is what a reset goes by. */
internal fun SQLiteDatabase.putDecision(eventId: String, values: ContentValues?) {
    val arguments = arrayOf(eventId)
    if (values == null) {
        delete(DECISIONS, "event_id = ?", arguments)
        return
    }
    val revision = query(DECISIONS, arrayOf("revision"), "event_id = ?", arguments, null, null, null).use {
        if (it.moveToFirst()) it.getLong(0) else null
    }
    values.put("revision", (revision ?: 0) + 1)
    if (revision == null) {
        values.put("event_id", eventId)
        insertOrThrow(DECISIONS, null, values)
    } else {
        check(update(DECISIONS, values, "event_id = ?", arguments) == 1) { "The decision was not stored" }
    }
}

/**
 * The last step of a switch: what is open ends at the position read here, under the lock, so that it
 * cannot be that of a switch committed later. A switch that cannot be completed stays open.
 */
internal suspend fun FinanceStore.completeSwitch(
    commit: (SQLiteDatabase, () -> Unit) -> Unit,
    events: EventRepository,
    stored: StoredProcessing.Stored,
): StoredProcessing.Stored {
    if (!stored.record.eligibility.open) return stored
    val after = events.position() ?: return stored
    val record = stored.record.copy(eligibility = stored.record.eligibility.complete(after))
    return try {
        writeProcessing(commit, stored, record)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        stored
    }
}
