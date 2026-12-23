package skobkin.bankrobber.storage

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

private const val RESTRICT = "ON DELETE RESTRICT ON UPDATE RESTRICT"

/**
 * One row per entity, its payload encrypted. Only the random IDs that tie the rows together are in
 * the clear, so that the database itself can hold them together.
 */
internal class FinanceDatabase(context: Context, path: String) :
    // The default error handler deletes a corrupt database; this one leaves the file alone.
    SQLiteOpenHelper(context, path, null, 1, DatabaseErrorHandler { }) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        // Rollback journal, and every commit is synced before the change returns.
        db.disableWriteAheadLogging()
        db.execSQL("PRAGMA synchronous = FULL")
    }

    override fun onCreate(db: SQLiteDatabase) {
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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}
