package skobkin.bankrobber.storage

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.RuleViolation
import skobkin.bankrobber.processing.ProcessingRecord
import skobkin.bankrobber.processing.switchPending
import java.io.Closeable
import java.io.File
import javax.crypto.AEADBadTagException

/**
 * The [FinanceDatabase], its key, the committed catalog and rules, shared by the repositories that use
 * them.
 *
 * One mutex guards all of it, so that every change starts from the last committed catalog. [open],
 * [retry], [reset] and [close] take it themselves. Everything else that touches the database, the key
 * or the state is only called inside [locked], or [reading] if it changes none of them.
 */
internal class FinanceStore(
    context: Context,
    private val databaseFile: File = databaseFile(context),
    private val keys: KeySource = keys(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val helper: FinanceDatabase = FinanceDatabase(context, databaseFile.absolutePath),
) {
    private val mutex = Mutex()
    private var cipher: RecordCipher? = null

    /** Why the state is [FinanceState.Unavailable]. */
    private var failure: Exception? = null

    private val mutableState = MutableStateFlow<FinanceState>(FinanceState.Loading)
    val state: StateFlow<FinanceState> = mutableState.asStateFlow()

    private val mutableRules = MutableStateFlow<RulesState>(RulesState.Loading)
    val rules: StateFlow<RulesState> = mutableRules.asStateFlow()

    /** Why [rules] is [RulesState.Unavailable]. */
    var rulesFailure: Exception? = null
        private set

    private val mutableProcessing = MutableStateFlow<ProcessingState>(ProcessingState.Loading)
    val processing: StateFlow<ProcessingState> = mutableProcessing.asStateFlow()

    /** Whether there is a processing record, readable or not. */
    @Volatile
    var processingRecorded = false
        private set

    /**
     * A change of the catalog that switches banks was stored while the record could not be read, so that the
     * next repair has to take every span as doubtful. Kept until that repair is committed. A mirror of the
     * database, read with every load.
     */
    @Volatile
    var unmadeSwitch = false
        private set

    /** Only for what has been committed. */
    fun committedUnmadeSwitch(unmade: Boolean) {
        unmadeSwitch = unmade
    }

    private val mutableChanges = MutableStateFlow(0L)

    /**
     * Rises after everything was read again and after every [changed], so that lists load again. A
     * [recheck] that ends in the state it began with does not raise it.
     */
    val changes: StateFlow<Long> = mutableChanges.asStateFlow()

    /** Only for something that has been committed. */
    fun changed() = mutableChanges.update { it + 1 }

    /** Not cancellable: an accepted change must reach the disk and the state. */
    suspend fun <T> locked(block: suspend () -> T): T =
        withContext(NonCancellable + io) { mutex.withLock { block() } }

    /** For a read that changes nothing: the caller can give up while it waits for the lock. */
    suspend fun <T> reading(block: () -> T): T = withContext(io) { mutex.withLock { block() } }

    suspend fun open() = locked { ensureOpened() }

    suspend fun retry() = locked { reload() }

    suspend fun reset() = locked {
        // Removing the files rather than the rows also works when the database is corrupt.
        helper.close()
        cipher = null
        SQLiteDatabase.deleteDatabase(databaseFile)
        check(!databaseFile.exists()) { "The database could not be deleted" }
        // No record is left, so a fresh key is safe and also gets rid of a broken one. Best effort.
        try {
            keys.delete()
        } catch (e: Exception) {
        }
        load()
    }

    /** Releases the database file. */
    suspend fun close() = locked { helper.close() }

    private suspend fun ensureOpened() {
        if (mutableState.value == FinanceState.Loading) load()
    }

    /** The committed catalog, after opening the storage if needed. Throws what made it unavailable. */
    suspend fun ready(): FinanceState.Ready {
        ensureOpened()
        return mutableState.value as? FinanceState.Ready ?: throw checkNotNull(failure)
    }

    /** Only for a catalog that has been committed. */
    fun publish(catalog: FinanceCatalog) {
        mutableState.value = FinanceState.Ready(catalog)
    }

    /** Only for rules that have been committed. */
    fun publish(rules: RulesState.Ready) {
        mutableRules.value = rules
    }

    /** Only for what has been committed or was just read. Never throws: a commit must not seem to fail. */
    fun publishProcessing(
        db: SQLiteDatabase,
        stored: StoredProcessing,
        catalog: FinanceState.Ready? = mutableState.value as? FinanceState.Ready,
    ) {
        processingRecorded = stored != StoredProcessing.None
        mutableProcessing.value = try {
            when (stored) {
                is StoredProcessing.Damaged -> ProcessingState.Damaged
                StoredProcessing.None -> ProcessingState.Ready(counts = decisionCounts(db))
                is StoredProcessing.Stored -> ProcessingState.Ready(
                    stored.record.eligibility.settings,
                    switching = switching(stored.record, catalog),
                    missed = stored.record.missed != null,
                    unreadableWithoutId = stored.record.gaps.count { it.eventId == null },
                    counts = decisionCounts(db),
                )
            }
        } catch (e: Exception) {
            ProcessingState.Unavailable(problemOf(e))
        }
    }

    /**
     * For a record that was only read: publishes it if what is shown is out of date, after a read that
     * failed or with a switch found to be pending.
     */
    fun publishRead(db: SQLiteDatabase, stored: StoredProcessing) {
        val shown = mutableProcessing.value
        val current = when (stored) {
            is StoredProcessing.Damaged -> shown == ProcessingState.Damaged
            StoredProcessing.None -> shown is ProcessingState.Ready
            is StoredProcessing.Stored -> shown is ProcessingState.Ready &&
                shown.switching == switching(stored.record, mutableState.value as? FinanceState.Ready)
        }
        if (!current) publishProcessing(db, stored)
    }

    /** Also a switch that left no open boundary; only the catalog tells of that one. */
    private fun switching(record: ProcessingRecord, catalog: FinanceState.Ready?): Boolean = unmadeSwitch ||
        if (catalog == null) {
            record.eligibility.open
        } else {
            record.switchPending(catalog.catalog.institutions.values, !catalog.readOnly)
        }

    /** After decisions were committed that leave the record as it is. Never throws. */
    fun publishCounts(db: SQLiteDatabase) {
        val ready = mutableProcessing.value as? ProcessingState.Ready ?: return
        mutableProcessing.value = try {
            ready.copy(counts = decisionCounts(db))
        } catch (e: Exception) {
            ProcessingState.Unavailable(problemOf(e))
        }
    }

    /**
     * Runs [write] through [commit]. A commit that failed may still have reached the disk: then
     * [arrived], asked after everything was read again, makes it a success. False in that case, because
     * what was read again is already published.
     */
    suspend fun committed(
        db: SQLiteDatabase,
        commit: (SQLiteDatabase, () -> Unit) -> Unit,
        arrived: suspend (SQLiteDatabase) -> Boolean,
        write: () -> Unit,
    ): Boolean {
        try {
            commit(db, write)
        } catch (e: Exception) {
            reload()
            val saved = try {
                arrived(database())
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                false
            }
            if (!saved) throw e
            return false
        }
        return true
    }

    /** A key that fails says nothing about any record, so the whole store is looked at again. */
    suspend fun <T> outageOnKeyFailure(block: suspend () -> T): T = try {
        block()
    } catch (e: KeyLostException) {
        recheck()
        throw e
    } catch (e: KeystoreUnavailableException) {
        recheck()
        throw e
    }

    /**
     * Runs a change. A commit that failed may have reached the disk, so after a failure only the disk
     * knows the state, and everything is read again. A change that a rule forbids was never begun.
     */
    suspend fun <T> reloadingOnFailure(change: suspend () -> T): T = try {
        change()
    } catch (e: RuleViolation) {
        throw e
    } catch (e: Exception) {
        reload()
        throw e
    }

    suspend fun reload() {
        helper.close()
        cipher = null
        load()
    }

    /** As [reload], after a key that failed: nothing was written, so without news nobody has to load again. */
    suspend fun recheck() {
        val before = mutableState.value to mutableRules.value
        helper.close()
        cipher = null
        load(before)
    }

    /** Never throws. */
    private suspend fun load(before: Pair<FinanceState, RulesState>? = null) {
        mutableState.value = try {
            read(openDatabase()).also { failure = null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            cipher = null
            failure = e
            rulesFailure = e
            mutableRules.value = RulesState.Unavailable(problemOf(e))
            mutableProcessing.value = ProcessingState.Unavailable(problemOf(e))
            FinanceState.Unavailable(problemOf(e))
        }
        if (mutableState.value to mutableRules.value != before) changed()
    }

    /** Opening may write, for an upgrade, so it can fail for lack of space as a change does. */
    private fun openDatabase(): SQLiteDatabase = try {
        writing { helper.open() }
    } catch (e: SQLiteException) {
        // Android has no type of its own for a file it may only read.
        if (databaseFile.isFile && !databaseFile.canWrite() && !damagedOrNewer()) throw NotWritableException(e)
        throw e
    }

    /** Whether reading shows that writing is not all that fails. Only says so when it is certain. */
    private fun damagedOrNewer(): Boolean = try {
        // The default error handler would delete a corrupt database.
        val keep = DatabaseErrorHandler { }
        SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY, keep).use {
            DatabaseUtils.queryNumEntries(it, "sqlite_master")
            it.version > FinanceDatabase.VERSION
        }
    } catch (_: SQLiteDatabaseCorruptException) {
        true
    } catch (_: SQLiteException) {
        false
    }

    private suspend fun read(db: SQLiteDatabase): FinanceState.Ready {
        // Before any record is judged: without the key none of them says anything about itself.
        if (hasRecords(db)) existingCipher()
        probeKeyOnTransactions(db)
        val catalog = readCatalog(db)
        loadRules(db)
        // Before processing is published, which tells whether a switch is pending.
        unmadeSwitch = readUnmadeSwitch(db)
        loadProcessing(db, catalog)
        return catalog
    }

    /**
     * All rules are read with the catalog, which also tries the key where they are the only records. A
     * table that cannot be read takes only the rules with it; a failure of the key takes everything.
     */
    private suspend fun loadRules(db: SQLiteDatabase) {
        mutableRules.value = try {
            readRules(db).also { rulesFailure = null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: KeyLostException) {
            throw e
        } catch (e: KeystoreUnavailableException) {
            throw e
        } catch (e: Exception) {
            rulesFailure = e
            RulesState.Unavailable(problemOf(e))
        }
    }

    /** As the rules: what cannot be read of processing takes only processing with it, unless it is the key. */
    private suspend fun loadProcessing(db: SQLiteDatabase, catalog: FinanceState.Ready) {
        try {
            publishProcessing(db, readProcessing(db), catalog)
        } catch (e: CancellationException) {
            throw e
        } catch (e: KeyLostException) {
            throw e
        } catch (e: KeystoreUnavailableException) {
            throw e
        } catch (e: Exception) {
            // Not known is not the same as none: a change of the catalog still has to look for it.
            processingRecorded = true
            mutableProcessing.value = ProcessingState.Unavailable(problemOf(e))
        }
    }

    /**
     * Transactions are not read here, but one is decrypted to learn whether the key works, which an
     * empty catalog would not tell. A bad record says nothing about the key, so a few may be tried.
     */
    private suspend fun probeKeyOnTransactions(db: SQLiteDatabase) {
        val rowIds: List<Long> = try {
            db.query(TRANSACTIONS, arrayOf("rowid"), null, null, null, null, null, "$PROBES").use {
                buildList { while (it.moveToNext()) add(it.getLong(0)) }
            }
        } catch (_: SQLiteException) {
            // Nor does a damaged page say anything about it. The catalog is read next and needs the key too.
            return
        }
        for (rowId in rowIds) {
            val (id, payload) = sealedTransaction(db, rowId) ?: continue
            try {
                decrypt(payload, RecordPurpose.TRANSACTION, id)
                return
            } catch (_: AEADBadTagException) {
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    /** The ID and payload of one row, null when it cannot be fetched. */
    private fun sealedTransaction(db: SQLiteDatabase, rowId: Long): Pair<String, ByteArray>? = try {
        db.query(TRANSACTIONS, arrayOf("id", "payload"), "rowid = $rowId", null, null, null, null).use {
            // A damaged row can read as NULL; without the checks that would pass for a failure of the key.
            if (it.moveToFirst()) it.getString(0)!! to it.getBlob(1)!! else null
        }
    } catch (_: RuntimeException) {
        null
    }

    private fun hasRecords(db: SQLiteDatabase): Boolean = ENCRYPTED_TABLES.any {
        try {
            DatabaseUtils.longForQuery(db, "SELECT EXISTS(SELECT 1 FROM $it)", null) > 0
        } catch (_: SQLiteException) {
            // It may hold records, so the key is needed and never replaced.
            true
        }
    }

    /** Tries once more with a key looked up again. A bad value throws as [RecordCipher.decrypt] does. */
    suspend fun decrypt(payload: ByteArray, purpose: RecordPurpose, recordId: String): ByteArray {
        val current = existingCipher()
        return try {
            keystore { current.decrypt(payload, purpose, recordId) }
        } catch (e: KeystoreUnavailableException) {
            cipher = null
            delay(RETRY_BACKOFF_MILLIS)
            val fresh = existingCipher()
            keystore { fresh.decrypt(payload, purpose, recordId) }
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

    /**
     * Calls [seal] with the cipher for new values. While nothing is stored there is nothing a key could
     * orphan: a missing one is created, and one that does not work is replaced, once. [seal] is then
     * called again, so it has to encrypt everything on every call.
     */
    suspend fun seal(db: SQLiteDatabase, seal: (RecordCipher) -> Unit) {
        if (hasRecords(db)) return seal(existingCipher())
        try {
            seal(lookUpCipher() ?: createCipher())
        } catch (_: KeystoreUnavailableException) {
            // All of them again: nothing sealed with the old key may be stored.
            seal(createCipher())
        }
    }

    private fun createCipher(): RecordCipher = RecordCipher(keystore { keys.create() }).also { cipher = it }

    fun database(): SQLiteDatabase = writing { helper.writableDatabase }

    /** Runs [write] in one transaction of [db]. */
    fun transaction(db: SQLiteDatabase, write: () -> Unit) = writing {
        db.beginTransaction()
        // Not in a finally block: after some failures, such as a full disk, SQLite has already rolled back
        // by itself. Ending the transaction then fails as well, which must not hide the reason.
        Closeable(db::endTransaction).use {
            write()
            db.setTransactionSuccessful()
        }
    }

    companion object {
        /** Where the app keeps its financial data, and under which key. */
        fun databaseFile(context: Context) = File(context.noBackupFilesDir, "finance.db")

        fun keys(): KeySource = KeystoreKeySource("finance-v1")

        private const val TRANSACTIONS = "transactions"
        private const val RULES = "rules"
        private const val PROCESSING = "processing"
        private const val DECISIONS = "event_decisions"
        private const val PROBES = 8

        /** Every table with encrypted records. While one has a row, the key is needed and never replaced. */
        private val ENCRYPTED_TABLES =
            Table.entries.map { it.sqlName } + TRANSACTIONS + RULES + PROCESSING + DECISIONS
        private const val ATTEMPTS = 3
        private const val RETRY_BACKOFF_MILLIS = 100L
    }
}
