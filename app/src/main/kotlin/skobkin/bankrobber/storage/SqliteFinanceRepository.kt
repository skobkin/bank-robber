package skobkin.bankrobber.storage

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.model.LosslessJson
import java.io.Closeable
import java.io.File
import javax.crypto.AEADBadTagException

/**
 * The catalog of [FinanceDatabase]. It is read as a whole and held in memory; a change writes only
 * the rows it touches. [mutex] guards the database, the cipher and the state, so that every change
 * starts from the last committed catalog.
 *
 * Entities, their serialized form and the messages of the parser hold user data. None of them may
 * reach a log or an exception that leaves this class.
 */
class SqliteFinanceRepository(
    context: Context,
    private val databaseFile: File = File(context.noBackupFilesDir, "finance.db"),
    private val keys: KeySource = KeystoreKeySource("finance-v1"),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : FinanceRepository {
    private val helper = FinanceDatabase(context, databaseFile.absolutePath)
    private val mutex = Mutex()
    private var cipher: RecordCipher? = null

    /** Why the state is [FinanceState.Unavailable]. */
    private var failure: Exception? = null

    private val mutableState = MutableStateFlow<FinanceState>(FinanceState.Loading)
    override val state: StateFlow<FinanceState> = mutableState.asStateFlow()

    override suspend fun open() = locked { ensureOpened() }

    override suspend fun update(transform: (FinanceCatalog) -> FinanceCatalog) = locked {
        ensureOpened()
        val current = when (val state = mutableState.value) {
            is FinanceState.Ready -> state
            else -> throw checkNotNull(failure)
        }
        if (current.readOnly) throw ReadOnlyCatalogException()
        val catalog = transform(current.catalog)
        if (catalog != current.catalog) {
            try {
                save(current.catalog, catalog)
            } catch (e: Exception) {
                // A commit that failed may have reached the disk, so only the disk knows the state.
                reload()
                throw e
            }
            mutableState.value = FinanceState.Ready(catalog)
        }
    }

    override suspend fun retry() = locked { reload() }

    override suspend fun reset() = locked {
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

    /** Not cancellable: an accepted change must reach the disk and the state. */
    private suspend fun <T> locked(block: suspend () -> T): T =
        withContext(NonCancellable + io) { mutex.withLock { block() } }

    private suspend fun ensureOpened() {
        if (mutableState.value == FinanceState.Loading) load()
    }

    private suspend fun reload() {
        helper.close()
        cipher = null
        load()
    }

    /** Never throws. */
    private suspend fun load() {
        mutableState.value = try {
            read(helper.writableDatabase).also { failure = null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            cipher = null
            failure = e
            FinanceState.Unavailable(problemOf(e))
        }
    }

    private suspend fun read(db: SQLiteDatabase): FinanceState.Ready {
        val rows = Table.entries.associateWith { rowIds(db, it) }
        // Before any record is judged: without the key none of them says anything about itself.
        if (rows.values.any { it.isNotEmpty() }) existingCipher()

        suspend fun <T : Any> records(
            table: Table,
            serializer: KSerializer<T>,
            accept: (T, Row) -> Boolean,
        ): List<T> = rows.getValue(table).mapNotNull { record(db, table, it, serializer, accept) }

        val institutions = records(Table.INSTITUTIONS, Institution.serializer()) { institution, row ->
            institution.id.value == row.id
        }.associateBy { it.id }
        val currencies = records(Table.CURRENCIES, Currency.serializer()) { currency, row ->
            currency.id.value == row.id
        }.associateBy { it.id }
        val accounts = records(Table.ACCOUNTS, Account.serializer()) { account, row ->
            account.id.value == row.id &&
                row.references == listOf(account.institutionId.value, account.currencyId.value) &&
                account.institutionId in institutions &&
                account.currencyId in currencies
        }.associateBy { it.id }
        val cards = records(Table.CARDS, Card.serializer()) { card, row ->
            card.id.value == row.id &&
                row.references == listOf(card.institutionId.value) &&
                card.institutionId in institutions &&
                card.accountIds.all { accounts[it]?.institutionId == card.institutionId } &&
                links(db, row.id) == card.accountIds.map { it.value to card.institutionId.value }.toSet()
        }.associateBy { it.id }

        val catalog = FinanceCatalog(institutions, accounts, cards, currencies)
        val readable = institutions.size + accounts.size + cards.size + currencies.size
        val unreadable = rows.values.sumOf { it.size } - readable + missingCards(db)
        return FinanceState.Ready(catalog, unreadable)
    }

    /** Cards that have links but no row. No record leads to such a link, so it is looked for on its own. */
    private fun missingCards(db: SQLiteDatabase): Int {
        val query = "SELECT COUNT(DISTINCT card_id) FROM $LINKS AS link " +
            "WHERE NOT EXISTS (SELECT 1 FROM cards WHERE id = link.card_id)"
        return DatabaseUtils.longForQuery(db, query, null).toInt()
    }

    /** By SQLite's own row number, which can be read even where a column cannot. */
    private fun rowIds(db: SQLiteDatabase, table: Table): List<Long> =
        db.query(table.sqlName, arrayOf("rowid"), null, null, null, null, null).use {
            buildList { while (it.moveToNext()) add(it.getLong(0)) }
        }

    /** The columns in the clear and the payload of one row. */
    private class Row(val id: String, val references: List<String>, val payload: ByteArray)

    /** Null when the row cannot be fetched, not even at the second attempt. */
    private fun fetch(db: SQLiteDatabase, table: Table, rowId: Long): Row? {
        val columns = arrayOf("id", "payload", *table.references)
        repeat(2) {
            try {
                db.query(table.sqlName, columns, "rowid = $rowId", null, null, null, null).use {
                    if (!it.moveToFirst()) return null
                    val references = List(table.references.size) { index -> it.getString(2 + index) }
                    return Row(it.getString(0), references, it.getBlob(1))
                }
            } catch (_: RuntimeException) {
            }
        }
        return null
    }

    /**
     * Null when the record cannot be read or [accept] finds it at odds with the database; it stays
     * there. Rows are fetched one by one so that a single bad or oversized one does not hide the
     * others. Failures of the key are thrown.
     */
    private suspend fun <T : Any> record(
        db: SQLiteDatabase,
        table: Table,
        rowId: Long,
        serializer: KSerializer<T>,
        accept: (T, Row) -> Boolean,
    ): T? {
        val row = fetch(db, table, rowId) ?: return null
        val plaintext = try {
            decrypt(row, table.purpose)
        } catch (e: AEADBadTagException) {
            return null
        } catch (e: IllegalArgumentException) {
            return null
        }
        // No key is involved from here on, so every failure counts against this record alone. That goes
        // for the query for its links as well: a damaged page there must not hide the other records.
        return try {
            // Unlike event payloads, strict: an unknown field would be dropped by the next change.
            val entity = Json.decodeFromString(serializer, plaintext.toString(Charsets.UTF_8))
            entity.takeIf { accept(it, row) }
        } catch (e: Exception) {
            null
        }
    }

    private fun links(db: SQLiteDatabase, cardId: String): Set<Pair<String, String>> {
        val columns = arrayOf("account_id", "institution_id")
        return db.query(LINKS, columns, "card_id = ?", arrayOf(cardId), null, null, null).use {
            buildSet { while (it.moveToNext()) add(it.getString(0) to it.getString(1)) }
        }
    }

    private suspend fun decrypt(row: Row, purpose: RecordPurpose): ByteArray {
        val current = existingCipher()
        return try {
            keystore { current.decrypt(row.payload, purpose, row.id) }
        } catch (e: KeystoreUnavailableException) {
            cipher = null
            delay(RETRY_BACKOFF_MILLIS)
            val fresh = existingCipher()
            keystore { fresh.decrypt(row.payload, purpose, row.id) }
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

    /** An entity to insert or update: its row without the payload, which is not yet encrypted. */
    private class Change(
        val table: Table,
        val id: String,
        val isNew: Boolean,
        val values: ContentValues,
        val json: String,
    )

    private fun <K, T> changes(
        table: Table,
        old: Map<K, T>,
        new: Map<K, T>,
        serializer: KSerializer<T>,
        id: (K) -> String,
        idOf: (T) -> K,
        references: (T) -> List<String> = { emptyList() },
    ): List<Change> = new.entries.filter { (key, value) -> old[key] != value }.map { (key, value) ->
        // Its row could never be read back.
        require(idOf(value) == key) { "An entity is stored under another ID" }
        val values = ContentValues()
        table.references.zip(references(value)).forEach { (column, reference) -> values.put(column, reference) }
        Change(table, id(key), key !in old, values, LosslessJson.encode(serializer, value))
    }

    private suspend fun save(old: FinanceCatalog, new: FinanceCatalog) {
        val db = writing { helper.writableDatabase }
        // In the order in which they have to be written: what is referred to comes first.
        val currencies = changes(
            Table.CURRENCIES,
            old.currencies,
            new.currencies,
            Currency.serializer(),
            CurrencyId::value,
            Currency::id,
        )
        val institutions = changes(
            Table.INSTITUTIONS,
            old.institutions,
            new.institutions,
            Institution.serializer(),
            InstitutionId::value,
            Institution::id,
        )
        val accounts = changes(
            Table.ACCOUNTS,
            old.accounts,
            new.accounts,
            Account.serializer(),
            AccountId::value,
            Account::id,
        ) { listOf(it.institutionId.value, it.currencyId.value) }
        val cards = changes(Table.CARDS, old.cards, new.cards, Card.serializer(), CardId::value, Card::id) {
            listOf(it.institutionId.value)
        }
        val changes = currencies + institutions + accounts + cards
        if (changes.isNotEmpty()) encrypt(db, changes)
        writing {
            db.beginTransaction()
            // Not in a finally block: after some failures, such as a full disk, SQLite has already rolled back
            // by itself. Ending the transaction then fails as well, which must not hide the reason.
            Closeable(db::endTransaction).use {
                write(db, old, new, changes)
                db.setTransactionSuccessful()
            }
        }
    }

    /**
     * Adds the payload to every change. While nothing is stored there is nothing a key could orphan:
     * a missing one is created, and one that does not work is replaced, once.
     */
    private suspend fun encrypt(db: SQLiteDatabase, changes: List<Change>) {
        if (Table.entries.any { DatabaseUtils.queryNumEntries(db, it.sqlName) > 0 }) {
            return encrypt(existingCipher(), changes)
        }
        try {
            encrypt(lookUpCipher() ?: createCipher(), changes)
        } catch (_: KeystoreUnavailableException) {
            // All of them again: nothing sealed with the old key may be stored.
            encrypt(createCipher(), changes)
        }
    }

    private fun encrypt(cipher: RecordCipher, changes: List<Change>) {
        for (change in changes) {
            val json = change.json.toByteArray(Charsets.UTF_8)
            change.values.put("payload", keystore { cipher.encrypt(json, change.table.purpose, change.id) })
        }
    }

    private fun createCipher(): RecordCipher = RecordCipher(keystore { keys.create() }).also { cipher = it }

    /** Never replaces a row, and fails unless every row it expects is there. */
    private fun write(db: SQLiteDatabase, old: FinanceCatalog, new: FinanceCatalog, changes: List<Change>) {
        for (change in changes) {
            if (change.isNew) {
                change.values.put("id", change.id)
                db.insertOrThrow(change.table.sqlName, null, change.values)
            } else {
                one(db.update(change.table.sqlName, change.values, "id = ?", arrayOf(change.id)))
            }
        }

        val relinked = (old.cards.keys + new.cards.keys).filter {
            old.cards[it]?.accountIds != new.cards[it]?.accountIds
        }
        for (cardId in relinked) {
            for (accountId in old.cards[cardId]?.accountIds.orEmpty()) {
                val arguments = arrayOf(cardId.value, accountId.value)
                one(db.delete(LINKS, "card_id = ? AND account_id = ?", arguments))
            }
        }

        fun delete(table: Table, ids: List<String>) {
            for (id in ids) one(db.delete(table.sqlName, "id = ?", arrayOf(id)))
        }
        delete(Table.CARDS, (old.cards.keys - new.cards.keys).map { it.value })
        delete(Table.ACCOUNTS, (old.accounts.keys - new.accounts.keys).map { it.value })
        delete(Table.INSTITUTIONS, (old.institutions.keys - new.institutions.keys).map { it.value })
        delete(Table.CURRENCIES, (old.currencies.keys - new.currencies.keys).map { it.value })

        for (cardId in relinked) {
            val card = new.cards[cardId] ?: continue
            for (accountId in card.accountIds) {
                val values = ContentValues().apply {
                    put("card_id", cardId.value)
                    put("account_id", accountId.value)
                    put("institution_id", card.institutionId.value)
                }
                db.insertOrThrow(LINKS, null, values)
            }
        }
    }

    private fun one(rows: Int) = check(rows == 1) { "The database does not match the catalog" }

    /** The tables of entities, with the columns that repeat references of the payload. */
    private enum class Table(val sqlName: String, val purpose: RecordPurpose, vararg val references: String) {
        INSTITUTIONS("institutions", RecordPurpose.INSTITUTION),
        CURRENCIES("currencies", RecordPurpose.CURRENCY),
        ACCOUNTS("accounts", RecordPurpose.ACCOUNT, "institution_id", "currency_id"),
        CARDS("cards", RecordPurpose.CARD, "institution_id"),
    }

    private companion object {
        const val LINKS = "card_accounts"
        const val ATTEMPTS = 3
        const val RETRY_BACKOFF_MILLIS = 100L
    }
}
