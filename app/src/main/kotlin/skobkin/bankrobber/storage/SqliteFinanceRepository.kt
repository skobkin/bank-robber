package skobkin.bankrobber.storage

import android.content.ContentValues
import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.Card
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Institution
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.RuleViolation
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.model.LosslessJson
import skobkin.bankrobber.processing.changedTo
import skobkin.bankrobber.processing.linkedSources
import java.io.File
import javax.crypto.AEADBadTagException

/**
 * The catalog of [FinanceDatabase]. It is read as a whole and held in memory; a change writes only
 * the rows it touches. The [FinanceStore] guards the database, so that every change starts from the
 * last committed catalog.
 *
 * Entities, their serialized form and the messages of the parser hold user data. None of them may
 * reach a log or an exception that leaves this class.
 */
class SqliteFinanceRepository internal constructor(
    private val store: FinanceStore,
    private val events: EventRepository?,
    private val commit: (SQLiteDatabase, () -> Unit) -> Unit = store::transaction,
) : FinanceRepository {
    constructor(
        context: Context,
        databaseFile: File = FinanceStore.databaseFile(context),
        keys: KeySource = FinanceStore.keys(),
        io: CoroutineDispatcher = Dispatchers.IO,
    ) : this(FinanceStore(context, databaseFile, keys, io), events = null)

    override val state: StateFlow<FinanceState> = store.state

    override suspend fun open() = store.open()

    override suspend fun update(transform: (FinanceCatalog) -> FinanceCatalog) = store.locked {
        val current = store.ready()
        if (current.readOnly) throw ReadOnlyCatalogException()
        val catalog = transform(current.catalog)
        if (catalog != current.catalog) {
            val switched = store.reloadingOnFailure {
                writing { requireUnused(store.database(), current.catalog, catalog) }
                save(current.catalog, catalog)
            }
            store.publish(catalog)
            store.changed()
            if (switched != null && events != null) store.completeSwitch(commit, events, switched)
        }
    }

    /**
     * What the change of the catalog switches in the processing record, null if nothing. A change of links
     * or of the archive switches banks on and off; a switch that was not made is made up for first. A record
     * that is damaged, or that the database does not give, is left alone: it does not keep the catalog
     * from changing. A switch that cannot be made for that is marked as such.
     */
    private suspend fun switchFor(db: SQLiteDatabase, old: FinanceCatalog, new: FinanceCatalog): Switch? {
        if (!store.processingRecorded) return null
        fun unmade() = Switch.Unmade.takeIf {
            linkedSources(old.institutions.values) != linkedSources(new.institutions.values)
        }
        val found = try {
            store.readProcessing(db)
        } catch (e: CancellationException) {
            throw e
        } catch (e: KeyLostException) {
            throw e
        } catch (e: KeystoreUnavailableException) {
            throw e
        } catch (_: Exception) {
            return unmade()
        }
        val stored = when (found) {
            is StoredProcessing.Stored -> found
            // The damage may pass, with the record as it was before this change.
            is StoredProcessing.Damaged -> return unmade()
            StoredProcessing.None -> return null
        }
        val next = stored.record.changedTo(
            stored.record.eligibility.settings,
            old.institutions.values,
            // A catalog with records missing is not changed.
            true,
            new.institutions.values,
            // Read here, directly before the commit.
            events?.position(),
            events?.lastKnown(),
            store.unmadeSwitch,
        )
        // Also written unchanged after an unmade switch, whose mark goes with it.
        if (next == stored.record && !store.unmadeSwitch) return null
        val switched = StoredProcessing.Stored(stored.revision + 1, next)
        return Switch.Made(switched, store.sealedRecord(db, switched.revision, next))
    }

    private sealed interface Switch {
        data object Unmade : Switch

        class Made(val stored: StoredProcessing.Stored, val values: ContentValues) : Switch
    }

    override suspend fun retry() = store.retry()

    override suspend fun reset() = store.reset()

    /** Releases the database file. */
    suspend fun close() = store.close()

    /**
     * Refuses what would change the meaning of a transaction, or leave it without what it refers to.
     * Only clear columns are counted, so that a transaction that cannot be read protects as much.
     */
    private fun requireUnused(db: SQLiteDatabase, old: FinanceCatalog, new: FinanceCatalog) {
        fun unused(kind: EntityKind, id: String, vararg columns: String) {
            val query = "SELECT COUNT(*) FROM transactions WHERE " + columns.joinToString(" OR ") { "$it = ?" }
            val count = DatabaseUtils.longForQuery(db, query, Array(columns.size) { id }).toInt()
            if (count > 0) throw RuleViolation(Violation.UsedByTransactions(kind, count))
        }
        // A deleted entity has no currency or code any more, so it differs too.
        for ((id, account) in old.accounts) {
            if (new.accounts[id]?.currencyId != account.currencyId) {
                unused(EntityKind.ACCOUNT, id.value, "account_id", "to_account_id")
            }
        }
        for (id in old.cards.keys - new.cards.keys) unused(EntityKind.CARD, id.value, "card_id", "to_card_id")
        for ((id, currency) in old.currencies) {
            if (new.currencies[id]?.code != currency.code) {
                unused(EntityKind.CURRENCY, id.value, "currency_id", "to_currency_id", "original_currency_id")
            }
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

    /** Returns the processing record if the change switched something in it. */
    private suspend fun save(old: FinanceCatalog, new: FinanceCatalog): StoredProcessing.Stored? {
        val db = store.database()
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
        if (changes.isNotEmpty()) store.seal(db) { encrypt(it, changes) }
        val switch = switchFor(db, old, new)
        val markReadable = switch == null || markReadable(db)
        commit(db) {
            write(db, old, new, changes)
            when (switch) {
                Switch.Unmade -> db.putUnmadeSwitch(markReadable)
                is Switch.Made -> {
                    db.putRecord(switch.values)
                    db.removeUnmadeSwitch(markReadable)
                }
                null -> Unit
            }
        }
        when (switch) {
            Switch.Unmade -> store.committedUnmadeSwitch(true)
            is Switch.Made -> {
                store.committedUnmadeSwitch(false)
                store.publishProcessing(db, switch.stored)
            }
            null -> Unit
        }
        return (switch as? Switch.Made)?.stored
    }

    /** Adds the payload to every change. */
    private fun encrypt(cipher: RecordCipher, changes: List<Change>) {
        for (change in changes) {
            val json = change.json.toByteArray(Charsets.UTF_8)
            change.values.put("payload", keystore { cipher.encrypt(json, change.table.purpose, change.id) })
        }
    }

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
}

internal suspend fun FinanceStore.readCatalog(db: SQLiteDatabase): FinanceState.Ready {
    val rows = Table.entries.associateWith { rowIds(db, it) }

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
private suspend fun <T : Any> FinanceStore.record(
    db: SQLiteDatabase,
    table: Table,
    rowId: Long,
    serializer: KSerializer<T>,
    accept: (T, Row) -> Boolean,
): T? {
    val row = fetch(db, table, rowId) ?: return null
    val plaintext = try {
        decrypt(row.payload, table.purpose, row.id)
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

/** The tables of entities, with the columns that repeat references of the payload. */
internal enum class Table(val sqlName: String, val purpose: RecordPurpose, vararg val references: String) {
    INSTITUTIONS("institutions", RecordPurpose.INSTITUTION),
    CURRENCIES("currencies", RecordPurpose.CURRENCY),
    ACCOUNTS("accounts", RecordPurpose.ACCOUNT, "institution_id", "currency_id"),
    CARDS("cards", RecordPurpose.CARD, "institution_id"),
}

private const val LINKS = "card_accounts"
