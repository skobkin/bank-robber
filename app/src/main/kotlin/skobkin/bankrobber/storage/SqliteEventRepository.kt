package skobkin.bankrobber.storage

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import androidx.core.database.sqlite.transaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventPosition
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.model.StoredEvent
import java.io.File
import javax.crypto.AEADBadTagException

/**
 * One row per event. Only the insertion number and the random event ID are stored in the clear, and
 * beside them the random ID of this database's lifetime.
 * [mutex] guards the database, the cipher and the history cache, which is what keeps the progressive
 * history load consistent with concurrent writes.
 */
class SqliteEventRepository(
    context: Context,
    scope: CoroutineScope,
    private val databaseFile: File = File(context.noBackupFilesDir, "events.db"),
    private val keys: KeySource = KeystoreKeySource("events-v1"),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** After every deletion, also one that failed and may have removed something. */
    private val onDeleted: () -> Unit = {},
) : EventRepository {
    private val helper = Database(context, databaseFile.absolutePath)
    private val mutex = Mutex()
    private var cipher: RecordCipher? = null
    private var cache: HistoryCache? = null
    private val reloads = MutableStateFlow(0)

    /** Behind [lastKnown], guarded by [mutex]: the lifetime once read, and the highest number seen. */
    private var lifetime: String? = null
    private var newest: Long? = null

    @Volatile
    private var known: EventPosition? = null

    private val mutableStatus = MutableStateFlow(StorageStatus())
    override val status: StateFlow<StorageStatus> = mutableStatus.asStateFlow()

    override val history: Flow<HistorySnapshot> = channelFlow {
        reloads.collectLatest {
            val view = MutableStateFlow(HistorySnapshot())
            val own = HistoryCache(view)
            try {
                mutex.withLock {
                    // A problem found earlier may be over, and its warning would advise the user to
                    // delete records that are about to be listed.
                    if (status.value.problem == null) ensureOpened() else refresh()
                    cache = own
                }
                coroutineScope {
                    launch { load(own) }
                    view.collect { send(it) }
                }
            } finally {
                withContext(NonCancellable) {
                    mutex.withLock { if (cache === own) cache = null }
                }
            }
        }
    }.flowOn(io).shareIn(
        scope,
        SharingStarted.WhileSubscribed(stopTimeoutMillis = CACHE_GRACE_MILLIS, replayExpirationMillis = 0),
        replay = 1,
    )

    init {
        scope.launch(io) { mutex.withLock { ensureOpened() } }
    }

    override suspend fun append(event: CapturedEvent) = write {
        ensureOpened()
        val seq = insertWithRetries(event)
        if (seq != null) remember(lifetime, seq)
        if (status.value.problem != null) {
            refresh()
        } else if (seq != null) {
            mutableStatus.update { it.copy(eventCount = it.eventCount + 1, lastEventAt = event.capturedAt) }
        }
        // Comes last: a load that was just started over lists the event itself.
        if (seq != null) {
            cache?.run {
                events[seq] = StoredEvent(seq, event, null)
                publish()
            }
        }
    }

    override suspend fun find(eventId: String): EventLookup = reading(EventLookup.Unavailable) { db ->
        val seq = findSeq(db, eventId) ?: return@reading EventLookup.Missing
        readWithRetry(db, seq, strict = true)?.let(EventLookup::Found) ?: EventLookup.Unreadable
    }

    override suspend fun position(): EventPosition? = reading(null) { db ->
        val id = lifetimeOf(db)
        val seq = DatabaseUtils.longForQuery(db, "SELECT seq FROM sqlite_sequence WHERE name = '$TABLE'", null)
        remember(id, seq)
        EventPosition(id, seq)
    }

    override fun lastKnown(): EventPosition? = known

    override suspend fun after(position: EventPosition?, limit: Int): EventRead =
        reading(EventRead.Unavailable) { db ->
            val id = lifetimeOf(db)
            if (position != null && position.lifetime != id) {
                remember(id, null)
                return@reading EventRead.OtherLifetime(id)
            }
            val start = position?.seq ?: 0
            // One more than asked for tells whether there is more.
            val seqs = db.query(TABLE, arrayOf(SEQ), "$SEQ > $start", null, null, null, "$SEQ ASC", "${limit + 1L}")
                .use { buildList { while (it.moveToNext()) add(it.getLong(0)) } }
            val rows = seqs.take(limit).map { rowAt(db, it) }
            val end = rows.lastOrNull()?.seq ?: start
            remember(id, end)
            EventRead.Batch(rows, EventPosition(id, end), seqs.size > limit)
        }

    override suspend fun exists(eventId: String): Boolean? = reading(null) { db -> findSeq(db, eventId) != null }

    override suspend fun existing(eventIds: Set<String>): Set<String>? = reading(null) { db ->
        val places = List(eventIds.size) { "?" }.joinToString()
        db.query(TABLE, arrayOf(UUID), "$UUID IN ($places)", eventIds.toTypedArray(), null, null, null).use {
            buildSet { while (it.moveToNext()) add(it.getString(0)) }
        }
    }

    /**
     * Runs [block] under the lock, or gives [failed]. A failure is not put into [status]: that is for
     * what keeps events from being recorded or listed.
     */
    private suspend fun <T> reading(failed: T, block: suspend (SQLiteDatabase) -> T): T = withContext(io) {
        mutex.withLock {
            try {
                block(helper.writableDatabase)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is KeystoreUnavailableException) cipher = null
                failed
            }
        }
    }

    /** Made on the first call, not by opening or appending, and gone with the file. */
    private fun lifetimeOf(db: SQLiteDatabase): String = db.transaction {
        execSQL("CREATE TABLE IF NOT EXISTS lifetime (id TEXT NOT NULL)")
        val stored = query("lifetime", arrayOf("id"), null, null, null, null, null).use {
            if (it.moveToFirst()) checkNotNull(it.getString(0)) else null
        }
        stored ?: java.util.UUID.randomUUID().toString()
            .also { execSQL("INSERT INTO lifetime (id) VALUES (?)", arrayOf(it)) }
    }

    private fun remember(id: String?, seq: Long?) {
        // Numbers of another database say nothing about this one.
        if (lifetime != null && lifetime != id) newest = null
        lifetime = id
        newest = listOfNotNull(newest, seq).maxOrNull()
        known = id?.let { read -> newest?.let { EventPosition(read, it) } }
    }

    private suspend fun rowAt(db: SQLiteDatabase, seq: Long): EventRow {
        readWithRetry(db, seq, strict = true)?.let { return EventRow.Readable(it) }
        return EventRow.Unreadable(seq, idAt(db, seq)?.takeIf(::isUuid))
    }

    /** Null if the row does not give it. Throws if it is not the row that fails. */
    private fun idAt(db: SQLiteDatabase, seq: Long): String? {
        var found = false
        return try {
            db.query(TABLE, arrayOf(UUID), "$SEQ = $seq", null, null, null, null).use {
                found = it.moveToFirst()
                if (found) it.getString(0) else null
            }
        } catch (e: RuntimeException) {
            if (found || isOfOneRow(e)) null else throw e
        }
    }

    override suspend fun setComment(eventId: String, comment: String?) = write {
        ensureOpened()
        val db = helper.writableDatabase
        val seq = findSeq(db, eventId) ?: throw NoSuchElementException("No such event")
        try {
            val cipher = existingCipher()
            // Refuses to touch a record that cannot be read.
            val payload = db.query(TABLE, arrayOf(PAYLOAD), "$SEQ = $seq", null, null, null, null).use {
                check(it.moveToFirst())
                it.getBlob(0)
            }
            keystore { cipher.decrypt(payload, RecordPurpose.PAYLOAD, eventId) }
            val blob = comment?.let {
                val json = LosslessJson.encode(String.serializer(), it).toByteArray(Charsets.UTF_8)
                keystore { cipher.encrypt(json, RecordPurpose.COMMENT, eventId) }
            }
            val values = ContentValues().apply { put(COMMENT, blob) }
            check(db.update(TABLE, values, "$SEQ = $seq", null) == 1) { "Comment not saved" }
        } catch (e: KeystoreUnavailableException) {
            cipher = null
            throw e
        }
        cache?.run {
            events[seq]?.let {
                events[seq] = it.copy(comment = comment)
                publish()
            }
        }
        Unit
    }

    override suspend fun delete(eventId: String) = deleting {
        ensureOpened()
        val db = helper.writableDatabase
        val seq = findSeq(db, eventId) ?: return@deleting
        if (db.delete(TABLE, "$SEQ = $seq", null) == 0) return@deleting
        var capturedAt: Long? = null
        cache?.run {
            capturedAt = events.remove(seq)?.event?.capturedAt
            unreadable.remove(seq)
            publish()
        }
        val current = status.value
        val newest = current.lastEventAt
        // Probing decrypts several records, so only do it when the newest time may have changed.
        val newestKept = capturedAt.let { it != null && newest != null && it < newest }
        if (current.problem == null && newestKept) {
            mutableStatus.value = current.copy(eventCount = current.eventCount - 1)
        } else {
            refresh()
        }
    }

    override suspend fun deleteAll() = deleting {
        // Removing the files rather than the rows also works when the database is corrupt.
        helper.close()
        cipher = null
        lifetime = null
        newest = null
        known = null
        SQLiteDatabase.deleteDatabase(databaseFile)
        check(!databaseFile.exists()) { "The database could not be deleted" }
        cache?.run {
            events.clear()
            unreadable.clear()
            done = true
            stalled = false
            keyFailed = false
            publish()
        }
        // No record is left, so a fresh key is safe and also gets rid of a broken one. Best effort.
        try {
            keys.delete()
        } catch (e: Exception) {
        }
        refresh()
    }

    override suspend fun retry() = write {
        helper.close()
        cipher = null
        // Restarts an interrupted history load, but only if the storage works again: until then the
        // records read so far can still be exported, and a new load would lose them.
        refresh()
    }

    private suspend fun deleting(block: suspend () -> Unit) = try {
        write(block)
    } finally {
        onDeleted()
    }

    /** Releases the database file. */
    suspend fun close() = write { helper.close() }

    /** Writes are not cancellable: once accepted, an event must reach the disk. */
    private suspend fun <T> write(block: suspend () -> T): T =
        withContext(NonCancellable + io) { mutex.withLock { block() } }

    private suspend fun ensureOpened() {
        if (!status.value.initialized) refresh()
    }

    /** Re-reads count, newest time and health. Never throws. */
    private suspend fun refresh() {
        var count = status.value.eventCount
        var last: Long? = null
        var problem: StorageProblem? = null
        try {
            val db = helper.writableDatabase
            count = DatabaseUtils.queryNumEntries(db, TABLE)
            if (count > 0) {
                // Capture time is encrypted, and the last row itself may be unreadable.
                last = seqsBefore(db, Long.MAX_VALUE, NEWEST_PROBE)
                    .mapNotNull { readWithRetry(db, it)?.event?.capturedAt }
                    .firstOrNull()
            }
            // Reading can work while recording still fails. A problem is over only when both work.
            if (status.value.problem != null) tryRecording(db)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = problemOf(e)
            if (problem == StorageProblem.KEYSTORE_UNAVAILABLE) cipher = null
        }
        mutableStatus.value = StorageStatus(true, count, last, problem)
        // A history load that an outage cut short can be started over now.
        if (problem == null && cache?.interrupted == true) {
            cache = null
            reloads.value++
        }
    }

    /** The cached cipher or one lookup of the key. Never creates a key. */
    private fun lookUpCipher(): RecordCipher? =
        cipher ?: keystore { keys.find() }?.let { key -> RecordCipher(key).also { cipher = it } }

    /**
     * Android 11 and older answer "no such key" also when the Keystore merely failed, so a missing
     * key is only believed after as many attempts as any other failure gets.
     */
    private suspend fun existingCipher(): RecordCipher {
        var attempt = 1
        while (true) {
            try {
                lookUpCipher()?.let { return it }
                if (attempt == ATTEMPTS) throw KeyLostException()
            } catch (e: KeystoreUnavailableException) {
                if (attempt == ATTEMPTS) throw e
            }
            delay(RETRY_BACKOFF_MILLIS * attempt++)
        }
    }

    /** Creates the key when there is nothing it could orphan. */
    private fun writingCipher(db: SQLiteDatabase): RecordCipher {
        lookUpCipher()?.let { return it }
        if (DatabaseUtils.queryNumEntries(db, TABLE) > 0) throw KeyLostException()
        return RecordCipher(keystore { keys.create() }).also { cipher = it }
    }

    /** Throws if the next event could not be recorded because of the key or for lack of space. */
    private fun tryRecording(db: SQLiteDatabase) {
        val cipher = writingCipher(db)
        keystore { cipher.encrypt(ByteArray(0), RecordPurpose.PAYLOAD, "") }
        // Storing the same version number again commits a page.
        writing { db.version = db.version }
    }

    /** The new row's number, or null when this event was already stored before this call. */
    private suspend fun insertWithRetries(event: CapturedEvent): Long? {
        var attempt = 1
        var inserting = false
        while (true) {
            try {
                val db = helper.writableDatabase
                // A failed attempt may still have committed; anything found before one is a repeat.
                findSeq(db, event.id)?.let { return if (inserting) it else null }
                val values = encryptedRow(writingCipher(db), event)
                inserting = true
                return writing { db.insertOrThrow(TABLE, null, values) }
            } catch (e: Exception) {
                cipher = null
                if (attempt == ATTEMPTS) {
                    mutableStatus.update { it.copy(problem = problemOf(e)) }
                    throw e
                }
                delay(RETRY_BACKOFF_MILLIS * attempt++)
            }
        }
    }

    private fun encryptedRow(cipher: RecordCipher, event: CapturedEvent): ContentValues {
        val json = LosslessJson.encode(CapturedEvent.serializer(), event).toByteArray(Charsets.UTF_8)
        return ContentValues().apply {
            put(UUID, event.id)
            put(PAYLOAD, keystore { cipher.encrypt(json, RecordPurpose.PAYLOAD, event.id) })
        }
    }

    private fun findSeq(db: SQLiteDatabase, eventId: String): Long? =
        db.query(TABLE, arrayOf(SEQ), "$UUID = ?", arrayOf(eventId), null, null, null).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }

    private fun seqsBefore(db: SQLiteDatabase, before: Long, limit: Int? = null): List<Long> =
        db.query(TABLE, arrayOf(SEQ), "$SEQ < $before", null, null, null, "$SEQ DESC", limit?.toString()).use {
            buildList { while (it.moveToNext()) add(it.getLong(0)) }
        }

    private class Row(val id: String, val payload: ByteArray, val comment: ByteArray?)

    /**
     * Null when the row is gone or cannot be read, not even at the second attempt. With [strict] a
     * failure that may not be the row's own is thrown instead.
     */
    private fun fetch(db: SQLiteDatabase, seq: Long, strict: Boolean): Row? {
        var failure: RuntimeException? = null
        repeat(2) {
            var found = false
            try {
                db.query(TABLE, arrayOf(UUID, PAYLOAD, COMMENT), "$SEQ = $seq", null, null, null, null).use {
                    if (!it.moveToFirst()) return null
                    found = true
                    return Row(it.getString(0), it.getBlob(1), if (it.isNull(2)) null else it.getBlob(2))
                }
            } catch (e: RuntimeException) {
                // Once the row is there, only what its columns hold can fail.
                failure = e.takeUnless { found || isOfOneRow(e) }
            }
        }
        if (strict) failure?.let { throw it }
        return null
    }

    /**
     * Null when this row cannot be read or decrypted; it stays in the database. Rows are fetched one
     * by one so that a single bad or oversized one does not hide the others.
     */
    private fun read(db: SQLiteDatabase, seq: Long, cipher: RecordCipher, strict: Boolean): StoredEvent? {
        val row = fetch(db, seq, strict) ?: return null
        val event = try {
            val json = keystore { cipher.decrypt(row.payload, RecordPurpose.PAYLOAD, row.id) }
            LosslessJson.decode(CapturedEvent.serializer(), json.toString(Charsets.UTF_8))
        } catch (e: AEADBadTagException) {
            return null
        } catch (e: IllegalArgumentException) {
            return null
        }
        // A damaged comment must not hide the captured event.
        val text = row.comment?.let {
            try {
                val json = keystore { cipher.decrypt(it, RecordPurpose.COMMENT, row.id) }
                LosslessJson.decode(String.serializer(), json.toString(Charsets.UTF_8))
            } catch (e: AEADBadTagException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
        }
        return StoredEvent(seq, event, text)
    }

    /** Decrypts newest first, releasing the lock between chunks so that writes get in. */
    private suspend fun load(target: HistoryCache) {
        var before = Long.MAX_VALUE
        var failuresInRow = 0
        while (!target.done && !target.stalled) {
            mutex.withLock {
                if (target.done) return@withLock
                try {
                    val db = helper.writableDatabase
                    val seqs = seqsBefore(db, before, CHUNK)
                    for (seq in seqs) {
                        try {
                            val event = readWithRetry(db, seq)
                            if (event == null) target.unreadable.add(seq) else target.events[seq] = event
                            failuresInRow = 0
                        } catch (e: KeystoreUnavailableException) {
                            cipher = null
                            target.unreadable.add(seq)
                            target.keyFailed = true
                            mutableStatus.update { it.copy(problem = StorageProblem.KEYSTORE_UNAVAILABLE) }
                            failuresInRow++
                        }
                        before = seq
                        if (failuresInRow == KEYSTORE_GIVE_UP) break
                    }
                    if (failuresInRow == KEYSTORE_GIVE_UP) {
                        target.unreadable.addAll(seqsBefore(db, before))
                        target.done = true
                    } else if (seqs.size < CHUNK) {
                        target.done = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    mutableStatus.update { it.copy(problem = problemOf(e)) }
                    if (e is KeyLostException) countRestAsUnreadable(target, before) else target.stalled = true
                }
                target.publish()
                // The storage may have recovered while this load was running. Then the warning is out
                // of date, or the records that were given up can be read after all.
                if (target.done && target.keyFailed == (status.value.problem == null)) refresh()
            }
        }
    }

    private fun countRestAsUnreadable(target: HistoryCache, before: Long) {
        try {
            target.unreadable.addAll(seqsBefore(helper.writableDatabase, before))
            target.keyFailed = true
            target.done = true
        } catch (e: Exception) {
            mutableStatus.update { it.copy(problem = StorageProblem.DATABASE_UNAVAILABLE) }
            target.stalled = true
        }
    }

    private suspend fun readWithRetry(db: SQLiteDatabase, seq: Long, strict: Boolean = false): StoredEvent? {
        val current = existingCipher()
        return try {
            read(db, seq, current, strict)
        } catch (e: KeystoreUnavailableException) {
            cipher = null
            delay(RETRY_BACKOFF_MILLIS)
            read(db, seq, existingCipher(), strict)
        }
    }

    private class HistoryCache(private val view: MutableStateFlow<HistorySnapshot>) {
        val events = HashMap<Long, StoredEvent>()
        val unreadable = HashSet<Long>()
        var done = false

        /**
         * A database error stopped the load. The snapshot then stays "loading", because the rows not
         * reached are neither listed nor counted and it must not pass for the whole history.
         */
        var stalled = false

        /** Records in [unreadable] may be fine: the key could not be used when it was their turn. */
        var keyFailed = false

        /** Only true once the load has ended: starting over a running one could go on forever. */
        val interrupted get() = stalled || (done && keyFailed)

        fun publish() {
            view.value = HistorySnapshot(
                events = events.values.sortedWith(NEWEST_FIRST),
                unreadableCount = unreadable.size,
                loading = !done,
                stopped = interrupted,
            )
        }
    }

    private class Database(context: Context, path: String) :
        // The default error handler deletes a corrupt database; this one leaves the file alone.
        SQLiteOpenHelper(context, path, null, 1, DatabaseErrorHandler { }) {
        override fun onConfigure(db: SQLiteDatabase) {
            // Rollback journal, and every commit is synced before the insert returns.
            db.disableWriteAheadLogging()
            db.execSQL("PRAGMA synchronous = FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS $TABLE ($SEQ INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    "$UUID TEXT NOT NULL UNIQUE, $PAYLOAD BLOB NOT NULL, $COMMENT BLOB)",
            )
            // Numbers go on above those of a deleted database, by which an open export review may
            // still tell records apart.
            db.execSQL("INSERT INTO sqlite_sequence (name, seq) VALUES ('$TABLE', ${System.currentTimeMillis()})")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private companion object {
        const val TABLE = "events"
        const val SEQ = "seq"
        const val UUID = "uuid"
        const val PAYLOAD = "payload"
        const val COMMENT = "comment"

        const val CHUNK = 16
        const val NEWEST_PROBE = 8
        const val ATTEMPTS = 3
        const val RETRY_BACKOFF_MILLIS = 100L
        const val KEYSTORE_GIVE_UP = 3
        const val CACHE_GRACE_MILLIS = 60_000L

        val NEWEST_FIRST = compareByDescending<StoredEvent> { it.event.capturedAt }.thenByDescending { it.seq }
    }
}

/** A row that is damaged or too large to be fetched. Android 8 reports the latter only later. */
internal fun isOfOneRow(e: RuntimeException): Boolean = e is SQLiteDatabaseCorruptException ||
    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && e is SQLiteBlobTooBigException)
