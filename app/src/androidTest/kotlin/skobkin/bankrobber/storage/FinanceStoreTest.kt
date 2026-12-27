package skobkin.bankrobber.storage

import android.content.Context
import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOpenHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.model.NotificationText
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlin.random.Random

/** What the store guarantees to every repository: upgrade, the key and how opening fails. */
@RunWith(AndroidJUnit4::class)
class FinanceStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "test-store-${UUID.randomUUID()}"
    private val file = File(context.noBackupFilesDir, "$name.db")
    private val freshFile = File(context.noBackupFilesDir, "$name-fresh.db")
    private val eventFile = File(context.noBackupFilesDir, "$name-events.db")
    private val keys = KeystoreKeySource(name)
    private val eventKeys = KeystoreKeySource("$name-events")
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val stores = mutableListOf<FinanceStore>()

    @After
    fun cleanUp() {
        runBlocking { stores.forEach { it.close() } }
        scope.cancel()
        file.setWritable(true)
        SQLiteDatabase.deleteDatabase(file)
        file.deleteRecursively()
        SQLiteDatabase.deleteDatabase(freshFile)
        SQLiteDatabase.deleteDatabase(eventFile)
        keys.delete()
        eventKeys.delete()
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    private fun store(source: KeySource = keys) =
        FinanceStore(context, file, source, Dispatchers.IO).also { stores += it }

    private suspend fun opened(source: KeySource = keys) =
        SqliteFinanceRepository(store(source)).also { it.open() }

    private val FinanceRepository.problem get() = (state.value as? FinanceState.Unavailable)?.problem

    private fun sample(catalog: FinanceCatalog): FinanceCatalog {
        val institution = InstitutionId("00000000-0000-0000-0000-000000000001")
        val currency = CurrencyId("00000000-0000-0000-0000-000000000002")
        val account = AccountId("00000000-0000-0000-0000-000000000003")
        return catalog
            .addInstitution(institution, "Example Bank", "opened in spring")
            .linkPackage(institution, "com.example.bank")
            .addCustomCurrency(currency, CurrencyDetails("POINTS", "Bonus points", "pts", 0))
            .addAccount(account, institution, AccountDetails("Everyday money", currency))
            .addCard(
                CardId("00000000-0000-0000-0000-000000000004"),
                institution,
                CardDetails("Blue plastic", "0042", setOf(account)),
            )
    }

    private fun <T> database(path: File = file, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    private fun SQLiteDatabase.dump(sql: String): List<String> = rawQuery(sql, null).use {
        buildList {
            while (it.moveToNext()) {
                add(
                    (0 until it.columnCount).joinToString("|") { column ->
                        if (it.getType(column) == Cursor.FIELD_TYPE_BLOB) {
                            it.getBlob(column).contentToString()
                        } else {
                            it.getString(column) ?: "NULL"
                        }
                    },
                )
            }
        }
    }

    private fun schema(path: File = file) =
        database(path) { it.dump("SELECT type, name, tbl_name, sql FROM sqlite_master ORDER BY name") }

    private fun version() = database { it.version }

    private fun rows(vararg tables: String = CATALOG_TABLES): List<String> = database { db ->
        tables.flatMap { table -> db.dump("SELECT * FROM $table ORDER BY 1, 2").map { "$table:$it" } }
    }

    /** The database of version 1, as 0.2.0 created it. Never change it. */
    private class Version1(context: Context, path: String) :
        SQLiteOpenHelper(context, path, null, 1, DatabaseErrorHandler { }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
            db.disableWriteAheadLogging()
        }

        override fun onCreate(db: SQLiteDatabase) {
            val restrict = "ON DELETE RESTRICT ON UPDATE RESTRICT"
            db.execSQL("CREATE TABLE institutions (id TEXT PRIMARY KEY NOT NULL, payload BLOB NOT NULL)")
            db.execSQL("CREATE TABLE currencies (id TEXT PRIMARY KEY NOT NULL, payload BLOB NOT NULL)")
            db.execSQL(
                "CREATE TABLE accounts (id TEXT PRIMARY KEY NOT NULL, " +
                    "institution_id TEXT NOT NULL REFERENCES institutions(id) $restrict, " +
                    "currency_id TEXT NOT NULL REFERENCES currencies(id) $restrict, " +
                    "payload BLOB NOT NULL, UNIQUE (id, institution_id))",
            )
            db.execSQL(
                "CREATE TABLE cards (id TEXT PRIMARY KEY NOT NULL, " +
                    "institution_id TEXT NOT NULL REFERENCES institutions(id) $restrict, " +
                    "payload BLOB NOT NULL, UNIQUE (id, institution_id))",
            )
            db.execSQL(
                "CREATE TABLE card_accounts (card_id TEXT NOT NULL, account_id TEXT NOT NULL, " +
                    "institution_id TEXT NOT NULL, PRIMARY KEY (card_id, account_id), " +
                    "FOREIGN KEY (card_id, institution_id) REFERENCES cards(id, institution_id) $restrict, " +
                    "FOREIGN KEY (account_id, institution_id) REFERENCES accounts(id, institution_id) $restrict)",
            )
            db.execSQL("CREATE INDEX accounts_institution ON accounts (institution_id)")
            db.execSQL("CREATE INDEX accounts_currency ON accounts (currency_id)")
            db.execSQL("CREATE INDEX cards_institution ON cards (institution_id)")
            db.execSQL("CREATE INDEX card_accounts_account ON card_accounts (account_id, institution_id)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Only creates")
    }

    /** A version 1 file with the sample catalog, encrypted as 0.2.0 did it. */
    private fun storedByVersion1(): FinanceCatalog {
        val catalog = sample(FinanceCatalog())
        val cipher = RecordCipher(keys.create())
        fun seal(purpose: RecordPurpose, id: String, json: String) =
            cipher.encrypt(json.toByteArray(), purpose, id)
        Version1(context, file.path).use { helper ->
            val db = helper.writableDatabase
            fun insert(sql: String, vararg arguments: Any) = db.execSQL(sql, arguments)
            for ((id, it) in catalog.institutions) {
                val json = LosslessJson.encode(Institution.serializer(), it)
                val payload = seal(RecordPurpose.INSTITUTION, id.value, json)
                insert("INSERT INTO institutions VALUES (?, ?)", id.value, payload)
            }
            for ((id, it) in catalog.currencies) {
                val json = LosslessJson.encode(Currency.serializer(), it)
                insert("INSERT INTO currencies VALUES (?, ?)", id.value, seal(RecordPurpose.CURRENCY, id.value, json))
            }
            for ((id, it) in catalog.accounts) {
                val json = LosslessJson.encode(Account.serializer(), it)
                insert(
                    "INSERT INTO accounts VALUES (?, ?, ?, ?)",
                    id.value,
                    it.institutionId.value,
                    it.currencyId.value,
                    seal(RecordPurpose.ACCOUNT, id.value, json),
                )
            }
            for ((id, it) in catalog.cards) {
                val json = LosslessJson.encode(Card.serializer(), it)
                insert(
                    "INSERT INTO cards VALUES (?, ?, ?)",
                    id.value,
                    it.institutionId.value,
                    seal(RecordPurpose.CARD, id.value, json),
                )
                for (account in it.accountIds) {
                    insert(
                        "INSERT INTO card_accounts VALUES (?, ?, ?)",
                        id.value,
                        account.value,
                        it.institutionId.value,
                    )
                }
            }
        }
        return catalog
    }

    private fun freshSchema(): List<String> {
        FinanceDatabase(context, freshFile.path).use { it.writableDatabase }
        return schema(freshFile)
    }

    @Test
    fun aVersion1DatabaseIsUpgradedWithoutRewritingARow() = test {
        val catalog = storedByVersion1()
        val before = rows()
        assertEquals(1, version())

        assertEquals(FinanceState.Ready(catalog), opened().state.value)
        assertEquals(2, version())
        assertEquals(before, rows())
        assertEquals(freshSchema(), schema())
    }

    @Test
    fun anUpgradeThatFailsHalfwayLeavesVersion1AndWorksOnRetry() = test {
        val catalog = storedByVersion1()
        // Takes the name of a table that the upgrade creates after others.
        database { it.execSQL("CREATE TABLE transaction_events (x)") }
        val rows = rows()
        val schema = schema()

        val repository = opened()
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, repository.problem)
        assertEquals(1, version())
        assertEquals(schema, schema())
        assertEquals(rows, rows())

        database { it.execSQL("DROP TABLE transaction_events") }
        repository.retry()
        assertEquals(FinanceState.Ready(catalog), repository.state.value)
        assertEquals(freshSchema(), schema())
        assertEquals(rows, rows())
    }

    /** With [full], the file cannot grow, which SQLite answers like a full disk. */
    private class SmallDisk(context: Context, path: String) : FinanceDatabase(context, path) {
        var full = true

        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            // Cannot be set below the size the file already has.
            if (full) db.maximumSize = 1
        }
    }

    @Test
    fun aDiskThatIsFullAtTheUpgradeIsReportedAsNotWritable() = test {
        val catalog = storedByVersion1()
        val rows = rows()
        val schema = schema()
        val disk = SmallDisk(context, file.path)
        val repository = SqliteFinanceRepository(
            FinanceStore(context, file, keys, Dispatchers.IO, disk).also { stores += it },
        ).also { it.open() }

        assertEquals(StorageProblem.NOT_WRITABLE, repository.problem)
        val error = runCatching { repository.update { it } }.exceptionOrNull()
        assertTrue("$error", error is NotWritableException)
        assertTrue("${error?.cause}", error?.cause is SQLiteFullException)
        assertEquals(1, version())
        assertEquals(schema, schema())
        assertEquals(rows, rows())

        disk.full = false
        repository.retry()
        assertEquals(FinanceState.Ready(catalog), repository.state.value)
    }

    /** A failure that SQLite answers by rolling back by itself, as it may when the disk is full. */
    private class RollsBack(context: Context, path: String) : FinanceDatabase(context, path) {
        override fun createVersion2(db: SQLiteDatabase) {
            super.createVersion2(db)
            // With the highest number taken, AUTOINCREMENT fails like a full disk.
            db.execSQL("CREATE TABLE used_up (n INTEGER PRIMARY KEY AUTOINCREMENT)")
            db.execSQL("INSERT INTO used_up VALUES (${Long.MAX_VALUE})")
            db.execSQL("INSERT INTO used_up DEFAULT VALUES")
        }
    }

    @Test
    fun aFullDiskIsNotHiddenByTheRollbackThatFollows() = test {
        storedByVersion1()
        val schema = schema()
        val repository = SqliteFinanceRepository(
            FinanceStore(context, file, keys, Dispatchers.IO, RollsBack(context, file.path)).also { stores += it },
        ).also { it.open() }
        assertEquals(StorageProblem.NOT_WRITABLE, repository.problem)
        assertEquals(1, version())
        assertEquals(schema, schema())
    }

    @Test
    fun aReadOnlyFileIsReportedAsNotWritable() = test {
        val catalog = storedByVersion1()
        val bytes = file.readBytes()
        assertTrue(file.setWritable(false))

        val repository = opened()
        assertEquals(StorageProblem.NOT_WRITABLE, repository.problem)

        assertTrue(file.setWritable(true))
        assertArrayEquals(bytes, file.readBytes())
        repository.retry()
        assertEquals(FinanceState.Ready(catalog), repository.state.value)
    }

    @Test
    fun aCorruptReadOnlyFileIsReportedAsUnreadable() = test {
        file.writeBytes(ByteArray(8192) { (it % 251).toByte() })
        val bytes = file.readBytes()
        assertTrue(file.setWritable(false))
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, opened().problem)
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test
    fun aReadOnlyFileOfANewerVersionIsReportedAsUnreadable() = test {
        storedByVersion1()
        database { it.version = 3 }
        val bytes = file.readBytes()
        assertTrue(file.setWritable(false))
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, opened().problem)
        assertArrayEquals(bytes, file.readBytes())
    }

    /** A list that was loaded before cannot tell otherwise that what it shows may be gone. */
    @Test
    fun theChangeSignalRisesWheneverEverythingIsReadAgain() = test {
        val store = store()
        val seen = mutableListOf(store.changes.value)
        store.open()
        seen += store.changes.value
        store.open()
        assertEquals("opened already", seen.last(), store.changes.value)
        store.retry()
        seen += store.changes.value
        store.locked { store.reload() }
        seen += store.changes.value
        store.reset()
        seen += store.changes.value
        assertEquals(seen.distinct().sorted(), seen)
    }

    @Test
    fun aPathThatIsNotAFileIsReportedAsUnreadable() = test {
        assertTrue(file.mkdir())
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, opened().problem)
    }

    @Test
    fun aDatabaseOfANewerVersionIsLeftAsItIs() = test {
        storedByVersion1()
        database { it.version = 3 }
        val bytes = file.readBytes()
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, opened().problem)
        assertArrayEquals(bytes, file.readBytes())
    }

    /** Adds a row as the transaction repository will store one, sealed with [cipher]. */
    private fun addTransaction(cipher: RecordCipher, damaged: Boolean = false): String {
        val id = UUID.randomUUID().toString()
        val payload = cipher.encrypt("{}".toByteArray(), RecordPurpose.TRANSACTION, id)
        if (damaged) payload[payload.size - 1] = (payload.last().toInt() xor 1).toByte()
        insertTransaction(id, payload)
        return id
    }

    private fun insertTransaction(id: String, payload: ByteArray) = database {
        it.execSQL(
            "INSERT INTO transactions (id, revision, review, day, occurred_at, payload) " +
                "VALUES (?, 1, 'DRAFT', 0, 0, ?)",
            arrayOf<Any>(id, payload),
        )
    }

    /** Nothing but [count] transactions, with the key they are sealed with. */
    private suspend fun onlyTransactions(count: Int = 1, damaged: Boolean = false) {
        opened().close()
        val cipher = RecordCipher(keys.create())
        repeat(count) { addTransaction(cipher, damaged) }
    }

    private suspend fun assertKeyProblem(source: FlakyKeySource, problem: StorageProblem) {
        val before = rows("transactions")
        val repository = opened(source)
        assertEquals(problem, repository.problem)
        assertTrue(runCatching { repository.update(::sample) }.isFailure)
        repository.retry()
        assertEquals(problem, repository.problem)
        assertEquals("never creates or replaces the key", 0, source.created)
        repository.close()
        assertEquals(before, rows("transactions"))
        assertEquals(emptyList<String>(), rows())
    }

    @Test
    fun aMissingKeyWithOnlyATransactionIsReportedAndNeverReplaced() = test {
        onlyTransactions()
        keys.delete()
        assertKeyProblem(FlakyKeySource(keys), StorageProblem.KEY_LOST)
        assertNull(keys.find())
    }

    @Test
    fun anUnusableKeyWithOnlyATransactionIsReportedAndNeverReplaced() = test {
        onlyTransactions()
        assertKeyProblem(FlakyKeySource(keys).apply { unusable = true }, StorageProblem.KEYSTORE_UNAVAILABLE)
    }

    /** The first row cannot even be handed to the key, so the next one has to tell. */
    @Test
    fun aBadTransactionDoesNotHideThatTheKeyIsUnusable() = test {
        opened().close()
        val cipher = RecordCipher(keys.create())
        insertTransaction("bad", byteArrayOf(0))
        addTransaction(cipher)
        assertKeyProblem(FlakyKeySource(keys).apply { unusable = true }, StorageProblem.KEYSTORE_UNAVAILABLE)
    }

    @Test
    fun aDamagedTransactionDoesNotCountAgainstTheKeyOrTheCatalog() = test {
        onlyTransactions(damaged = true)
        val before = rows("transactions")
        val source = FlakyKeySource(keys)
        val repository = opened(source)
        assertEquals(FinanceState.Ready(FinanceCatalog()), repository.state.value)
        repository.update(::sample)
        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), repository.state.value)
        assertEquals(0, source.created)
        assertEquals(before, rows("transactions"))
    }

    @Test
    fun aTransactionThatReadsAsNullDoesNotCountAgainstTheKey() = test {
        onlyTransactions(count = 2)
        zeroFirstTransactionHeader(file)
        assertEquals(FinanceState.Ready(FinanceCatalog()), opened().state.value)
    }

    /** Which index the store asks for a transaction is up to SQLite, so all of them are damaged. */
    private fun damageTransactionIndexes() {
        val (size, roots) = database { db ->
            val indexes = "SELECT rootpage FROM sqlite_master WHERE type = 'index' AND tbl_name = 'transactions'"
            DatabaseUtils.longForQuery(db, "PRAGMA page_size", null) to db.dump(indexes).map(String::toLong)
        }
        assertTrue(roots.isNotEmpty())
        RandomAccessFile(file, "rw").use {
            for (root in roots) {
                it.seek((root - 1) * size)
                it.write(ByteArray(size.toInt()))
            }
        }
    }

    @Test
    fun damagedIndexesOfTheTransactionsDoNotLockTheCatalog() = test {
        val repository = opened()
        repository.update(::sample)
        addTransaction(RecordCipher(checkNotNull(keys.find())))
        repository.close()
        damageTransactionIndexes()

        repository.retry()

        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), repository.state.value)
    }

    /** With an empty catalog only the damaged table is left to say whether the key is needed. */
    @Test
    fun damagedIndexesOfTheOnlyRecordsDoNotLockTheStore() = test {
        onlyTransactions()
        damageTransactionIndexes()
        val source = FlakyKeySource(keys)
        val repository = opened(source)
        assertEquals(FinanceState.Ready(FinanceCatalog()), repository.state.value)

        // Taken for empty, the damaged table would let a key that is not found now be replaced.
        source.missing = 1
        repository.update(::sample)

        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), repository.state.value)
        assertEquals(0, source.created)
    }

    @Test
    fun aCatalogSaveKeepsTheKeyOfTheTransactions() = test {
        onlyTransactions()
        val source = FlakyKeySource(keys)
        val repository = opened(source)
        repository.update(::sample)
        assertEquals(0, source.created)
        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), repository.state.value)
    }

    @Test
    fun repositoriesOnOneStoreShareTheCommittedCatalog() = test {
        val store = store()
        val first = SqliteFinanceRepository(store)
        val second = SqliteFinanceRepository(store)
        first.update(::sample)
        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), second.state.value)
    }

    @Test
    fun resetRemovesTransactionsAndLeavesEventsAndComments() = test {
        val events = SqliteEventRepository(context, scope, eventFile, eventKeys)
        val event = event()
        events.append(event)
        events.setComment(event.id, "kept")

        val repository = opened()
        repository.update(::sample)
        val cipher = RecordCipher(keys.find()!!)
        val from = addTransaction(cipher)
        val to = addTransaction(cipher)
        database {
            it.execSQL("INSERT INTO transaction_events VALUES ('$from', '${event.id}')")
            it.execSQL("INSERT INTO transaction_relations VALUES ('$from', '$to', 'FEE')")
        }

        repository.reset()
        assertEquals(FinanceState.Ready(FinanceCatalog()), repository.state.value)
        assertEquals(
            emptyList<String>(),
            rows("transactions", "transaction_events", "transaction_relations", *CATALOG_TABLES),
        )
        assertNull(keys.find())

        events.close()
        val reopened = SqliteEventRepository(context, scope, eventFile, eventKeys)
        val stored = reopened.history.first { !it.loading }.events.single()
        assertEquals(event to "kept", stored.event to stored.comment)
        reopened.close()
    }

    private fun event() = CapturedEvent(
        id = UUID.randomUUID().toString(),
        type = EventType.POSTED,
        capturedAt = Random.nextLong(1, 1_000),
        timezoneId = "Europe/Moscow",
        utcOffsetSeconds = 10_800,
        packageName = "com.example.bank",
        appLabel = "Label",
        key = "key",
        notificationId = 1,
        tag = null,
        groupKey = null,
        group = null,
        isGroupSummary = false,
        channelId = "c",
        flags = 0,
        category = null,
        postTime = 1_000,
        notificationWhen = 1_000,
        removalReason = null,
        template = null,
        text = NotificationText(title = "title"),
        extras = emptyList(),
    )

    private companion object {
        val CATALOG_TABLES = arrayOf("institutions", "currencies", "accounts", "cards", "card_accounts")
    }
}
