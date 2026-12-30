package skobkin.bankrobber.storage

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper

private const val RESTRICT = "ON DELETE RESTRICT ON UPDATE RESTRICT"

/**
 * One row per entity or transaction, its payload encrypted. In the clear are the random IDs that tie
 * the rows together, so that the database itself can hold them together, and of transactions also
 * what lists are sorted and filtered by.
 */
internal open class FinanceDatabase(context: Context, path: String) :
    // The default error handler deletes a corrupt database; this one leaves the file alone.
    SQLiteOpenHelper(context, path, null, VERSION, DatabaseErrorHandler { }) {
    private var failure: SQLiteException? = null

    /**
     * As [getWritableDatabase], but throws what made creating or upgrading fail. SQLite may have rolled
     * back by itself then, after which the helper's own rollback fails and would be all that shows.
     */
    fun open(): SQLiteDatabase {
        failure = null
        return try {
            writableDatabase
        } catch (e: SQLiteException) {
            throw failure ?: e
        }
    }

    private fun remembering(write: () -> Unit) = try {
        write()
    } catch (e: SQLiteException) {
        failure = e
        throw e
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        // Rollback journal, and every commit is synced before the change returns.
        db.disableWriteAheadLogging()
        db.execSQL("PRAGMA synchronous = FULL")
    }

    override fun onCreate(db: SQLiteDatabase) = remembering {
        db.execSQL("CREATE TABLE institutions (id TEXT PRIMARY KEY NOT NULL, payload BLOB NOT NULL)")
        db.execSQL("CREATE TABLE currencies (id TEXT PRIMARY KEY NOT NULL, payload BLOB NOT NULL)")
        db.execSQL(
            "CREATE TABLE accounts (id TEXT PRIMARY KEY NOT NULL, " +
                "institution_id TEXT NOT NULL REFERENCES institutions(id) $RESTRICT, " +
                "currency_id TEXT NOT NULL REFERENCES currencies(id) $RESTRICT, " +
                "payload BLOB NOT NULL, UNIQUE (id, institution_id))",
        )
        db.execSQL(
            "CREATE TABLE cards (id TEXT PRIMARY KEY NOT NULL, " +
                "institution_id TEXT NOT NULL REFERENCES institutions(id) $RESTRICT, " +
                "payload BLOB NOT NULL, UNIQUE (id, institution_id))",
        )
        // Both keys carry the institution, so a link across institutions cannot be stored.
        db.execSQL(
            "CREATE TABLE card_accounts (card_id TEXT NOT NULL, account_id TEXT NOT NULL, " +
                "institution_id TEXT NOT NULL, PRIMARY KEY (card_id, account_id), " +
                "FOREIGN KEY (card_id, institution_id) REFERENCES cards(id, institution_id) $RESTRICT, " +
                "FOREIGN KEY (account_id, institution_id) REFERENCES accounts(id, institution_id) $RESTRICT)",
        )
        db.execSQL("CREATE INDEX accounts_institution ON accounts (institution_id)")
        db.execSQL("CREATE INDEX accounts_currency ON accounts (currency_id)")
        db.execSQL("CREATE INDEX cards_institution ON cards (institution_id)")
        db.execSQL("CREATE INDEX card_accounts_account ON card_accounts (account_id, institution_id)")
        createVersion2(db)
        createVersion3(db)
        createVersion4(db)
        createVersion5(db)
    }

    /** The helper runs this in one transaction with the version number, so it happens as a whole or not at all. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = remembering {
        if (oldVersion < 2) createVersion2(db)
        if (oldVersion < 3) createVersion3(db)
        if (oldVersion < 4) createVersion4(db)
        if (oldVersion < 5) createVersion5(db)
    }

    /** Only adds to version 1: no existing row is written. `accounts` is read to build its new index. */
    protected open fun createVersion2(db: SQLiteDatabase) {
        // What the keys of transactions refer to, so that the currency of a used account cannot change.
        db.execSQL("CREATE UNIQUE INDEX accounts_id_currency ON accounts (id, currency_id)")
        db.execSQL(
            "CREATE TABLE transactions (id TEXT PRIMARY KEY NOT NULL, revision INTEGER NOT NULL, " +
                "review TEXT NOT NULL CHECK (review IN ('DRAFT', 'NEEDS_REVIEW', 'APPROVED', 'IGNORED')), " +
                "day INTEGER NOT NULL, occurred_at INTEGER NOT NULL, " +
                "account_id TEXT, currency_id TEXT REFERENCES currencies(id) $RESTRICT, " +
                "card_id TEXT REFERENCES cards(id) $RESTRICT, " +
                "to_account_id TEXT, to_currency_id TEXT REFERENCES currencies(id) $RESTRICT, " +
                "to_card_id TEXT REFERENCES cards(id) $RESTRICT, " +
                "original_currency_id TEXT REFERENCES currencies(id) $RESTRICT, " +
                "payload BLOB NOT NULL, " +
                // A key with a null column is not checked, so an account must not come without a currency.
                "CHECK (account_id IS NULL OR currency_id IS NOT NULL), " +
                "CHECK (to_account_id IS NULL OR to_currency_id IS NOT NULL), " +
                "CHECK (account_id IS NULL OR to_account_id IS NULL OR account_id <> to_account_id), " +
                "FOREIGN KEY (account_id, currency_id) REFERENCES accounts(id, currency_id) $RESTRICT, " +
                "FOREIGN KEY (to_account_id, to_currency_id) REFERENCES accounts(id, currency_id) $RESTRICT)",
        )
        // No key into the database of events: it is a file of its own.
        db.execSQL(
            "CREATE TABLE transaction_events (" +
                "transaction_id TEXT NOT NULL REFERENCES transactions(id) $RESTRICT, " +
                "event_id TEXT NOT NULL, PRIMARY KEY (transaction_id, event_id))",
        )
        db.execSQL(
            "CREATE TABLE transaction_relations (" +
                "from_id TEXT NOT NULL REFERENCES transactions(id) $RESTRICT, " +
                "to_id TEXT NOT NULL REFERENCES transactions(id) $RESTRICT, " +
                "kind TEXT NOT NULL CHECK (kind IN ('FEE', 'REFUND', 'REVERSAL', 'RELATED')), " +
                "PRIMARY KEY (from_id, to_id), CHECK (from_id <> to_id), " +
                "CHECK (kind <> 'RELATED' OR from_id < to_id))",
        )
        // One relation for a pair, whichever way round it is.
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

    /** Without foreign keys, so that a rule never keeps the catalog from changing. */
    private fun createVersion3(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE rules (id TEXT PRIMARY KEY NOT NULL, institution_id TEXT NOT NULL, " +
                "revision INTEGER NOT NULL, payload BLOB NOT NULL)",
        )
    }

    /** What background processing keeps: its state, and one decision for each event it handled. */
    private fun createVersion4(db: SQLiteDatabase) {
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

    /**
     * A row in `unmade_switch` says that a change of the catalog was stored without its switch. `manual_events`
     * names the events that the owner linked and that the walk has still to take into account.
     */
    private fun createVersion5(db: SQLiteDatabase) {
        db.execSQL(CREATE_UNMADE_SWITCH)
        db.execSQL(CREATE_MANUAL_EVENTS)
    }

    companion object {
        const val VERSION = 5

        const val CREATE_MANUAL_EVENTS = "CREATE TABLE manual_events (event_id TEXT PRIMARY KEY NOT NULL)"

        const val CREATE_UNMADE_SWITCH = "CREATE TABLE unmade_switch (id INTEGER PRIMARY KEY CHECK (id = 1))"
    }
}
