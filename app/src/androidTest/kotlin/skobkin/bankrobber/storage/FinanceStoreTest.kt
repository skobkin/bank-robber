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
import skobkin.bankrobber.finance.rules.Rule
import skobkin.bankrobber.finance.rules.purchase
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.model.NotificationText
import java.io.File
import java.io.RandomAccessFile
import java.math.BigDecimal
import java.util.UUID
import javax.crypto.Cipher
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
        SqliteFinanceRepository(store(source), events = null).also { it.open() }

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

    /** What 0.3.0 created on top of version 1. Never change it. */
    private class Version2(context: Context, path: String) :
        SQLiteOpenHelper(context, path, null, 2, DatabaseErrorHandler { }) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.setForeignKeyConstraintsEnabled(true)
            db.disableWriteAheadLogging()
        }

        override fun onCreate(db: SQLiteDatabase) = error("Only upgrades")

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            val restrict = "ON DELETE RESTRICT ON UPDATE RESTRICT"
            db.execSQL("CREATE UNIQUE INDEX accounts_id_currency ON accounts (id, currency_id)")
            db.execSQL(
                "CREATE TABLE transactions (id TEXT PRIMARY KEY NOT NULL, revision INTEGER NOT NULL, " +
                    "review TEXT NOT NULL CHECK (review IN ('DRAFT', 'NEEDS_REVIEW', 'APPROVED', 'IGNORED')), " +
                    "day INTEGER NOT NULL, occurred_at INTEGER NOT NULL, " +
                    "account_id TEXT, currency_id TEXT REFERENCES currencies(id) $restrict, " +
                    "card_id TEXT REFERENCES cards(id) $restrict, " +
                    "to_account_id TEXT, to_currency_id TEXT REFERENCES currencies(id) $restrict, " +
                    "to_card_id TEXT REFERENCES cards(id) $restrict, " +
                    "original_currency_id TEXT REFERENCES currencies(id) $restrict, " +
                    "payload BLOB NOT NULL, " +
                    "CHECK (account_id IS NULL OR currency_id IS NOT NULL), " +
                    "CHECK (to_account_id IS NULL OR to_currency_id IS NOT NULL), " +
                    "CHECK (account_id IS NULL OR to_account_id IS NULL OR account_id <> to_account_id), " +
                    "FOREIGN KEY (account_id, currency_id) REFERENCES accounts(id, currency_id) $restrict, " +
                    "FOREIGN KEY (to_account_id, to_currency_id) REFERENCES accounts(id, currency_id) $restrict)",
            )
            db.execSQL(
                "CREATE TABLE transaction_events (" +
                    "transaction_id TEXT NOT NULL REFERENCES transactions(id) $restrict, " +
                    "event_id TEXT NOT NULL, PRIMARY KEY (transaction_id, event_id))",
            )
            db.execSQL(
                "CREATE TABLE transaction_relations (" +
                    "from_id TEXT NOT NULL REFERENCES transactions(id) $restrict, " +
                    "to_id TEXT NOT NULL REFERENCES transactions(id) $restrict, " +
                    "kind TEXT NOT NULL CHECK (kind IN ('FEE', 'REFUND', 'REVERSAL', 'RELATED')), " +
                    "PRIMARY KEY (from_id, to_id), CHECK (from_id <> to_id), " +
                    "CHECK (kind <> 'RELATED' OR from_id < to_id))",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX transaction_relations_pair " +
                    "ON transaction_relations (min(from_id, to_id), max(from_id, to_id))",
            )
            db.execSQL("CREATE INDEX transaction_relations_to ON transaction_relations (to_id)")
            db.execSQL("CREATE INDEX transaction_events_event ON transaction_events (event_id)")
            db.execSQL("CREATE INDEX transactions_day ON transactions (day, occurred_at, id)")
            db.execSQL("CREATE INDEX transactions_review ON transactions (review, day, occurred_at, id)")
            db.execSQL("CREATE INDEX transactions_account ON transactions (account_id, currency_id)")
            db.execSQL("CREATE INDEX transactions_to_account ON transactions (to_account_id, to_currency_id)")
            db.execSQL("CREATE INDEX transactions_currency ON transactions (currency_id)")
            db.execSQL("CREATE INDEX transactions_to_currency ON transactions (to_currency_id)")
            db.execSQL("CREATE INDEX transactions_original_currency ON transactions (original_currency_id)")
            db.execSQL("CREATE INDEX transactions_card ON transactions (card_id)")
            db.execSQL("CREATE INDEX transactions_to_card ON transactions (to_card_id)")
        }
    }

    private val frozenFirst = "00000000-0000-0000-0000-000000000011"
    private val frozenSecond = "00000000-0000-0000-0000-000000000012"
    private val frozenEvent = "00000000-0000-0000-0000-000000000021"

    private fun frozenTransaction(id: String, type: String) =
        """{"id":"$id","type":"$type","occurrence":{"at":1780000000000,"offsetSeconds":14400,"zone":null},""" +
            """"createdAt":1000,"editedAt":2000,"review":"DRAFT","settlement":"UNKNOWN",""" +
            """"primary":{"accountId":"00000000-0000-0000-0000-000000000003","cardId":null,""" +
            """"money":{"amount":"500","currencyId":"00000000-0000-0000-0000-000000000002"}},""" +
            """"destination":{"accountId":null,"cardId":null,"money":{"amount":null,"currencyId":null}},""" +
            """"original":{"amount":null,"currencyId":null},"merchant":"Example Market","description":null,""" +
            """"notes":null,"payee":null,"category":null,"budgetTag":null,"labels":[],"mergedFrom":[]}"""

    /** A version 2 file as 0.3.0 left it, with the records of [sample] and two transactions, all literal. */
    private fun storedByVersion2() {
        Version1(context, file.path).use { it.writableDatabase }
        val key = keys.create()
        // Sealed here and not by the app, so that the format and the names of the purposes are frozen too.
        fun seal(purpose: String, id: String, json: String): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD("bankrobber/v1|$purpose|$id".toByteArray())
            val sealed = cipher.doFinal(json.toByteArray())
            return byteArrayOf(1, cipher.iv.size.toByte()) + cipher.iv + sealed
        }
        val institution = "00000000-0000-0000-0000-000000000001"
        val currency = "00000000-0000-0000-0000-000000000002"
        val account = "00000000-0000-0000-0000-000000000003"
        val card = "00000000-0000-0000-0000-000000000004"
        Version2(context, file.path).use { helper ->
            val db = helper.writableDatabase
            fun insert(sql: String, vararg arguments: Any) = db.execSQL(sql, arguments)
            insert(
                "INSERT INTO institutions VALUES (?, ?)",
                institution,
                seal(
                    "INSTITUTION",
                    institution,
                    """{"id":"$institution","name":"Example Bank","notes":"opened in spring",""" +
                        """"packages":["com.example.bank"],"archived":false}""",
                ),
            )
            insert(
                "INSERT INTO currencies VALUES (?, ?)",
                currency,
                seal(
                    "CURRENCY",
                    currency,
                    """{"id":"$currency","code":"POINTS","name":"Bonus points","symbol":"pts","precision":0}""",
                ),
            )
            insert(
                "INSERT INTO accounts VALUES (?, ?, ?, ?)",
                account,
                institution,
                currency,
                seal(
                    "ACCOUNT",
                    account,
                    """{"id":"$account","institutionId":"$institution","name":"Everyday money",""" +
                        """"currencyId":"$currency","aliases":[],"notes":null,"archived":false}""",
                ),
            )
            insert(
                "INSERT INTO cards VALUES (?, ?, ?)",
                card,
                institution,
                seal(
                    "CARD",
                    card,
                    """{"id":"$card","institutionId":"$institution","name":"Blue plastic","aliases":[],""" +
                        """"lastFour":"0042","accountIds":["$account"],"notes":null,"archived":false}""",
                ),
            )
            insert("INSERT INTO card_accounts VALUES (?, ?, ?)", card, account, institution)
            for ((id, type) in listOf(frozenFirst to "EXPENSE", frozenSecond to "INCOME")) {
                insert(
                    "INSERT INTO transactions VALUES " +
                        "(?, 3, 'DRAFT', 20602, 1780000000000, ?, ?, NULL, NULL, NULL, NULL, NULL, ?)",
                    id,
                    account,
                    currency,
                    seal("TRANSACTION", id, frozenTransaction(id, type)),
                )
            }
            insert("INSERT INTO transaction_events VALUES (?, ?)", frozenFirst, frozenEvent)
            insert("INSERT INTO transaction_relations VALUES (?, ?, 'FEE')", frozenFirst, frozenSecond)
        }
    }

    private val version2Tables = CATALOG_TABLES + arrayOf("transactions", "transaction_events", "transaction_relations")

    private suspend fun assertVersion2Readable(repository: SqliteFinanceRepository, store: FinanceStore) {
        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), repository.state.value)
        assertEquals(RulesState.Ready(emptyList()), store.rules.value)
        val transactions = SqliteTransactionRepository(store)
        for (id in listOf(frozenFirst, frozenSecond)) {
            val found = transactions.find(TransactionId(id)) as TransactionLookup.Found
            assertEquals(3, found.stored.revision)
            assertEquals("Example Market", found.stored.transaction.merchant)
            assertEquals(0, BigDecimal("500").compareTo(found.stored.transaction.primary.money.amount))
            assertEquals(1, found.relations.size)
            assertEquals(if (id == frozenFirst) setOf(frozenEvent) else emptySet<String>(), found.events)
        }
    }

    @Test
    fun aVersion2DatabaseIsUpgradedWithoutRewritingARow() = test {
        storedByVersion2()
        val before = rows(*version2Tables)
        assertEquals(2, version())

        val store = store()
        val repository = SqliteFinanceRepository(store, events = null).also { it.open() }
        assertVersion2Readable(repository, store)
        assertEquals(5, version())
        assertEquals(before, rows(*version2Tables))
        assertEquals(freshSchema(), schema())
    }

    @Test
    fun anUpgradeFromVersion2ThatFailsLeavesItAndWorksOnRetry() = test {
        storedByVersion2()
        // Takes the name of the table that the upgrade creates.
        database { it.execSQL("CREATE TABLE rules (x)") }
        val rows = rows(*version2Tables)
        val schema = schema()

        val store = store()
        val repository = SqliteFinanceRepository(store, events = null).also { it.open() }
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, repository.problem)
        assertEquals(RulesState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE), store.rules.value)
        assertEquals(2, version())
        assertEquals(schema, schema())
        assertEquals(rows, rows(*version2Tables))

        database { it.execSQL("DROP TABLE rules") }
        repository.retry()
        assertVersion2Readable(repository, store)
        assertEquals(freshSchema(), schema())
        assertEquals(rows, rows(*version2Tables))
    }

    /** What 0.4.0 created on top of version 2. Never change it. */
    private class Version3(context: Context, path: String) :
        SQLiteOpenHelper(context, path, null, 3, DatabaseErrorHandler { }) {
        override fun onCreate(db: SQLiteDatabase) = error("Only upgrades")

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL(
                "CREATE TABLE rules (id TEXT PRIMARY KEY NOT NULL, institution_id TEXT NOT NULL, " +
                    "revision INTEGER NOT NULL, payload BLOB NOT NULL)",
            )
        }
    }

    /** [storedByVersion2] as 0.4.0 left it after one rule was saved. */
    private fun storedByVersion3() {
        storedByVersion2()
        val json = LosslessJson.encode(Rule.serializer(), purchase)
        val payload = RecordCipher(checkNotNull(keys.find()))
            .encrypt(json.toByteArray(), RecordPurpose.RULE, purchase.id.value)
        Version3(context, file.path).use {
            it.writableDatabase.execSQL(
                "INSERT INTO rules VALUES (?, ?, 1, ?)",
                arrayOf<Any>(purchase.id.value, purchase.institutionId.value, payload),
            )
        }
    }

    private val version3Tables = version2Tables + "rules"

    private suspend fun assertVersion3Readable(repository: SqliteFinanceRepository, store: FinanceStore) {
        assertEquals(FinanceState.Ready(sample(FinanceCatalog())), repository.state.value)
        val rules = store.rules.value as RulesState.Ready
        assertEquals(listOf(purchase), rules.rules.map { it.rule })
        val found = SqliteTransactionRepository(store).find(TransactionId(frozenFirst)) as TransactionLookup.Found
        assertEquals(setOf(frozenEvent), found.events)
    }

    @Test
    fun aVersion3DatabaseIsUpgradedWithoutRewritingARow() = test {
        storedByVersion3()
        val before = rows(*version3Tables)
        assertEquals(3, version())

        val store = store()
        val repository = SqliteFinanceRepository(store, events = null).also { it.open() }
        assertVersion3Readable(repository, store)
        assertEquals(5, version())
        assertEquals(before, rows(*version3Tables))
        assertEquals(freshSchema(), schema())
    }

    @Test
    fun anUpgradeFromVersion3ThatFailsLeavesItAndWorksOnRetry() = test {
        storedByVersion3()
        // Takes the name of the table that the upgrade creates last.
        database { it.execSQL("CREATE TABLE event_decisions (x)") }
        val rows = rows(*version3Tables)
        val schema = schema()

        val store = store()
        val repository = SqliteFinanceRepository(store, events = null).also { it.open() }
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, repository.problem)
        assertEquals(3, version())
        assertEquals(schema, schema())
        assertEquals(rows, rows(*version3Tables))

        database { it.execSQL("DROP TABLE event_decisions") }
        repository.retry()
        assertVersion3Readable(repository, store)
        assertEquals(freshSchema(), schema())
        assertEquals(rows, rows(*version3Tables))
    }

    /** What the first build with processing created on top of version 3. Never change it. */
    private class Version4(context: Context, path: String) :
        SQLiteOpenHelper(context, path, null, 4, DatabaseErrorHandler { }) {
        override fun onCreate(db: SQLiteDatabase) = error("Only upgrades")

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL(
                "CREATE TABLE processing (id INTEGER PRIMARY KEY CHECK (id = 1), revision INTEGER NOT NULL, " +
                    "payload BLOB NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE event_decisions (event_id TEXT PRIMARY KEY NOT NULL, state TEXT NOT NULL " +
                    "CHECK (state IN ('WAITING','UNCERTAIN','TASK','UNMATCHED','PROBLEM','DONE')), " +
                    "revision INTEGER NOT NULL, payload BLOB NOT NULL)",
            )
            db.execSQL("CREATE INDEX event_decisions_state ON event_decisions (state)")
        }
    }

    /** [storedByVersion3] with a record of processing and one decision. */
    private fun storedByVersion4() {
        storedByVersion3()
        val cipher = RecordCipher(checkNotNull(keys.find()))
        val record = cipher.encrypt("{}".toByteArray(), RecordPurpose.PROCESSING, "1")
        val decision = cipher.encrypt("{}".toByteArray(), RecordPurpose.DECISION, frozenEvent)
        Version4(context, file.path).use {
            it.writableDatabase.execSQL("INSERT INTO processing VALUES (1, 1, ?)", arrayOf<Any>(record))
            it.writableDatabase.execSQL(
                "INSERT INTO event_decisions VALUES (?, 'DONE', 1, ?)",
                arrayOf<Any>(frozenEvent, decision),
            )
        }
    }

    private val version4Tables = version3Tables + "processing" + "event_decisions"

    @Test
    fun aVersion4DatabaseIsUpgradedWithoutRewritingARow() = test {
        storedByVersion4()
        val before = rows(*version4Tables)
        assertEquals(4, version())

        val store = store()
        val repository = SqliteFinanceRepository(store, events = null).also { it.open() }
        assertVersion3Readable(repository, store)
        assertEquals(5, version())
        assertEquals(before, rows(*version4Tables))
        assertEquals(freshSchema(), schema())
        assertEquals(false, (store.processing.value as ProcessingState.Ready).switching)
    }

    private suspend fun assertFailedUpgradeLeaves(old: Int, tables: Array<String>, taken: String) {
        // Takes the name of a table that the upgrade creates.
        database { it.execSQL("CREATE TABLE $taken (x)") }
        val rows = rows(*tables)
        val schema = schema()

        val store = store()
        val repository = SqliteFinanceRepository(store, events = null).also { it.open() }
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, repository.problem)
        assertEquals(old, version())
        assertEquals(schema, schema())
        assertEquals(rows, rows(*tables))

        database { it.execSQL("DROP TABLE $taken") }
        repository.retry()
        assertVersion3Readable(repository, store)
        assertEquals(5, version())
        assertEquals(freshSchema(), schema())
        assertEquals(rows, rows(*tables))
    }

    @Test
    fun anUpgradeFromVersion4ThatFailsLeavesItAndWorksOnRetry() = test {
        storedByVersion4()
        assertFailedUpgradeLeaves(4, version4Tables, "unmade_switch")
    }

    @Test
    fun anUpgradeFromVersion3ThatFailsAtTheLastStepLeavesVersion3() = test {
        storedByVersion3()
        assertFailedUpgradeLeaves(3, version3Tables, "unmade_switch")
    }

    /** Nothing but one sealed row, added by [insert]; then the key goes. */
    private suspend fun assertKeyNeededFor(table: String, purpose: RecordPurpose, recordId: String, insert: String) {
        opened().close()
        val payload = RecordCipher(keys.create()).encrypt("{}".toByteArray(), purpose, recordId)
        database { it.execSQL(insert, arrayOf<Any>(payload)) }
        keys.delete()
        val before = rows(table)

        val source = FlakyKeySource(keys)
        val repository = opened(source)
        assertEquals(StorageProblem.KEY_LOST, repository.problem)
        assertTrue(runCatching { repository.update(::sample) }.isFailure)
        assertEquals("never creates or replaces the key", 0, source.created)
        assertNull(keys.find())
        repository.close()
        assertEquals(before, rows(table))
    }

    @Test
    fun aMissingKeyWithOnlyTheProcessingRecordIsReportedAndNeverReplaced() = test {
        assertKeyNeededFor("processing", RecordPurpose.PROCESSING, "1", "INSERT INTO processing VALUES (1, 1, ?)")
    }

    @Test
    fun aMissingKeyWithOnlyADecisionIsReportedAndNeverReplaced() = test {
        assertKeyNeededFor(
            "event_decisions",
            RecordPurpose.DECISION,
            frozenEvent,
            "INSERT INTO event_decisions VALUES ('$frozenEvent', 'DONE', 1, ?)",
        )
    }

    @Test
    fun aVersion1DatabaseIsUpgradedWithoutRewritingARow() = test {
        val catalog = storedByVersion1()
        val before = rows()
        assertEquals(1, version())

        assertEquals(FinanceState.Ready(catalog), opened().state.value)
        assertEquals(5, version())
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
            events = null,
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
            events = null,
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
        database { it.version = FinanceDatabase.VERSION + 1 }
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

    /** The catalog is the same after it, so only the signal can tell that the rules are there again. */
    @Test
    fun rulesThatCanBeReadAgainRaiseTheChangeSignal() = test {
        // A table that cannot be read may hold records, which without a key would be a lost one.
        keys.create()
        val store = store()
        store.open()
        database { it.execSQL("ALTER TABLE rules RENAME TO rules_away") }
        store.retry()
        val catalog = store.state.value
        assertEquals(RulesState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE), store.rules.value)
        database { it.execSQL("ALTER TABLE rules_away RENAME TO rules") }
        val before = store.changes.value

        store.locked { store.recheck() }

        assertEquals(catalog, store.state.value)
        assertTrue(store.rules.value is RulesState.Ready)
        assertTrue(store.changes.value > before)

        val after = store.changes.value
        store.locked { store.recheck() }
        assertEquals("nothing new", after, store.changes.value)
    }

    @Test
    fun aPathThatIsNotAFileIsReportedAsUnreadable() = test {
        assertTrue(file.mkdir())
        assertEquals(StorageProblem.DATABASE_UNAVAILABLE, opened().problem)
    }

    @Test
    fun aDatabaseOfANewerVersionIsLeftAsItIs() = test {
        storedByVersion1()
        database { it.version = FinanceDatabase.VERSION + 1 }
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
        zeroFirstRecordHeader(file, "transactions")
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
        val first = SqliteFinanceRepository(store, events = null)
        val second = SqliteFinanceRepository(store, events = null)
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
