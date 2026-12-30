package skobkin.bankrobber.storage

import android.content.ContentValues
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** What the database itself guarantees, without the catalog rules or the repository. */
@RunWith(AndroidJUnit4::class)
class FinanceDatabaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.noBackupFilesDir, "test-schema-${UUID.randomUUID()}.db")
    private val helper = FinanceDatabase(context, file.absolutePath)

    @After
    fun cleanUp() {
        helper.close()
        SQLiteDatabase.deleteDatabase(file)
    }

    private fun SQLiteDatabase.foreignKeys() = rawQuery("PRAGMA foreign_keys", null).use {
        it.moveToFirst()
        it.getInt(0)
    }

    /** Two institutions, "i" and "j", each with an account and a card; only those of "i" are linked. */
    private fun filled(): SQLiteDatabase = helper.writableDatabase.apply {
        execSQL("INSERT INTO institutions VALUES ('i', x'00'), ('j', x'00')")
        execSQL("INSERT INTO currencies VALUES ('c', x'00'), ('d', x'00')")
        execSQL("INSERT INTO accounts VALUES ('a', 'i', 'c', x'00'), ('b', 'j', 'c', x'00')")
        execSQL("INSERT INTO cards VALUES ('k', 'i', x'00'), ('l', 'j', x'00')")
        execSQL("INSERT INTO card_accounts VALUES ('k', 'a', 'i')")
    }

    private fun SQLiteDatabase.refuses(sql: String) {
        assertThrows(sql, SQLiteConstraintException::class.java) { execSQL(sql) }
    }

    @Test
    fun foreignKeysAreOnAtEveryOpen() {
        assertEquals(1, helper.writableDatabase.foreignKeys())
        helper.close()
        assertEquals(1, helper.writableDatabase.foreignKeys())
    }

    @Test
    fun anAccountNeedsAKnownInstitutionAndCurrency() {
        val db = filled()
        db.refuses("INSERT INTO accounts VALUES ('x', 'unknown', 'c', x'00')")
        db.refuses("INSERT INTO accounts VALUES ('x', 'i', 'unknown', x'00')")
        db.refuses("UPDATE accounts SET currency_id = 'unknown' WHERE id = 'b'")
    }

    @Test
    fun whatIsReferredToCannotBeDeletedOrRenamed() {
        val db = filled()
        db.refuses("DELETE FROM institutions WHERE id = 'i'")
        db.refuses("DELETE FROM currencies WHERE id = 'c'")
        db.refuses("DELETE FROM accounts WHERE id = 'a'")
        db.refuses("DELETE FROM cards WHERE id = 'k'")
        db.refuses("UPDATE institutions SET id = 'z' WHERE id = 'i'")
        db.refuses("UPDATE currencies SET id = 'z' WHERE id = 'c'")
    }

    @Test
    fun aLinkCannotCrossInstitutionsWhicheverItNames() {
        val db = filled()
        // Card of "i" with the account of "j".
        db.refuses("INSERT INTO card_accounts VALUES ('k', 'b', 'i')")
        db.refuses("INSERT INTO card_accounts VALUES ('k', 'b', 'j')")
        // Card of "j" with the account of "i".
        db.refuses("INSERT INTO card_accounts VALUES ('l', 'a', 'j')")
        db.refuses("INSERT INTO card_accounts VALUES ('l', 'a', 'i')")
    }

    @Test
    fun aLinkedAccountOrCardCannotMoveToAnotherInstitution() {
        val db = filled()
        db.refuses("UPDATE accounts SET institution_id = 'j' WHERE id = 'a'")
        db.refuses("UPDATE cards SET institution_id = 'j' WHERE id = 'k'")
    }

    @Test
    fun aRowCanBeRewrittenWhileItIsReferredTo() {
        val db = filled()
        db.execSQL("UPDATE accounts SET institution_id = 'i', currency_id = 'd', payload = x'01' WHERE id = 'a'")
        db.execSQL("UPDATE cards SET institution_id = 'i', payload = x'01' WHERE id = 'k'")
        db.execSQL("UPDATE institutions SET payload = x'01' WHERE id = 'i'")
    }

    /** [filled] with what only a transaction will refer to: a currency, an account and a card. */
    private fun withTransactions(): SQLiteDatabase = filled().apply {
        execSQL("INSERT INTO currencies VALUES ('u', x'00')")
        execSQL("INSERT INTO accounts VALUES ('e', 'i', 'd', x'00')")
        execSQL("INSERT INTO cards VALUES ('m', 'i', x'00')")
    }

    /** A valid row without a single reference, with [columns] put over it. */
    private fun SQLiteDatabase.insertTransaction(id: String, vararg columns: Pair<String, Any?>) {
        val row = mapOf(
            "id" to id,
            "revision" to 1,
            "review" to "DRAFT",
            "day" to 0,
            "occurred_at" to 0,
            "payload" to byteArrayOf(0),
        ) + columns
        val values = ContentValues()
        for ((column, value) in row) {
            when (value) {
                null -> values.putNull(column)
                is Int -> values.put(column, value)
                is ByteArray -> values.put(column, value)
                else -> values.put(column, value as String)
            }
        }
        insertOrThrow("transactions", null, values)
    }

    private fun SQLiteDatabase.refusesTransaction(vararg columns: Pair<String, Any?>) {
        assertThrows(columns.toList().toString(), SQLiteConstraintException::class.java) {
            insertTransaction("refused", *columns)
        }
    }

    private val sides = listOf("account_id" to "currency_id", "to_account_id" to "to_currency_id")

    @Test
    fun aPartialTransactionIsAccepted() {
        val db = withTransactions()
        db.insertTransaction("empty")
        db.insertTransaction("currency", "currency_id" to "u")
        db.insertTransaction("to-currency", "to_currency_id" to "u")
        db.insertTransaction("original", "original_currency_id" to "u")
        db.insertTransaction("card", "card_id" to "m")
        db.insertTransaction("to-card", "to_card_id" to "m")
        db.insertTransaction("side", "account_id" to "a", "currency_id" to "c")
        db.insertTransaction("to-side", "to_account_id" to "a", "to_currency_id" to "c")
        db.insertTransaction(
            "both",
            "account_id" to "a",
            "currency_id" to "c",
            "to_account_id" to "e",
            "to_currency_id" to "d",
        )
    }

    @Test
    fun aTransactionNeedsItsOwnColumns() {
        val db = withTransactions()
        for (column in listOf("id", "revision", "review", "day", "occurred_at", "payload")) {
            db.refusesTransaction(column to null)
        }
        db.insertTransaction("taken")
        db.refusesTransaction("id" to "taken")
    }

    @Test
    fun onlyTheReviewStatesAreStored() {
        val db = withTransactions()
        for (review in listOf("DRAFT", "NEEDS_REVIEW", "APPROVED", "IGNORED")) {
            db.insertTransaction(review, "review" to review)
        }
        db.refusesTransaction("review" to "approved")
        db.refusesTransaction("review" to "")
    }

    @Test
    fun aSideWithAnAccountHasTheCurrencyOfThatAccount() {
        val db = withTransactions()
        for ((account, currency) in sides) {
            db.refusesTransaction(account to "a")
            db.refusesTransaction(account to "a", currency to "d")
            db.refusesTransaction(account to "unknown", currency to "c")
        }
    }

    @Test
    fun aTransactionRefersOnlyToWhatIsStored() {
        val db = withTransactions()
        for (column in listOf("currency_id", "to_currency_id", "original_currency_id", "card_id", "to_card_id")) {
            db.refusesTransaction(column to "unknown")
        }
    }

    @Test
    fun theTwoAccountsOfATransactionDiffer() {
        val db = withTransactions()
        db.refusesTransaction(
            "account_id" to "a",
            "currency_id" to "c",
            "to_account_id" to "a",
            "to_currency_id" to "c",
        )
    }

    @Test
    fun theCurrencyOfAUsedAccountCannotChange() {
        for ((account, currency) in sides) {
            val db = withTransactions()
            db.insertTransaction(account, account to "e", currency to "d")
            db.refuses("UPDATE accounts SET currency_id = 'c' WHERE id = 'e'")
            db.execSQL("UPDATE accounts SET currency_id = 'd', payload = x'01' WHERE id = 'e'")
            db.execSQL("DELETE FROM transactions")
            db.execSQL("UPDATE accounts SET currency_id = 'c' WHERE id = 'e'")
            helper.close()
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test
    fun whatATransactionRefersToCannotBeDeletedOrRenamed() {
        val uses = listOf(
            Triple("accounts", "e", arrayOf("account_id" to "e", "currency_id" to "d")),
            Triple("accounts", "e", arrayOf("to_account_id" to "e", "to_currency_id" to "d")),
            Triple("cards", "m", arrayOf("card_id" to "m")),
            Triple("cards", "m", arrayOf("to_card_id" to "m")),
            Triple("currencies", "u", arrayOf("currency_id" to "u")),
            Triple("currencies", "u", arrayOf("to_currency_id" to "u")),
            Triple("currencies", "u", arrayOf("original_currency_id" to "u")),
        )
        val db = withTransactions()
        for ((table, id, columns) in uses) {
            db.insertTransaction("t", *columns)
            db.refuses("DELETE FROM $table WHERE id = '$id'")
            db.refuses("UPDATE $table SET id = 'z' WHERE id = '$id'")
            db.execSQL("DELETE FROM transactions")
        }
        db.execSQL("DELETE FROM accounts WHERE id = 'e'")
        db.execSQL("DELETE FROM cards WHERE id = 'm'")
        db.execSQL("DELETE FROM currencies WHERE id = 'u'")
    }

    @Test
    fun anEventLinkNeedsItsTransactionAndIsStoredOnce() {
        val db = withTransactions()
        db.insertTransaction("s")
        db.insertTransaction("t")
        db.execSQL("INSERT INTO transaction_events VALUES ('s', 'event'), ('t', 'event'), ('t', 'other')")
        db.refuses("INSERT INTO transaction_events VALUES ('t', 'event')")
        db.refuses("INSERT INTO transaction_events VALUES ('unknown', 'event')")
        db.refuses("INSERT INTO transaction_events VALUES ('t', NULL)")
        db.refuses("INSERT INTO transaction_events VALUES (NULL, 'event')")
        db.refuses("DELETE FROM transactions WHERE id = 's'")
        db.refuses("UPDATE transactions SET id = 'z' WHERE id = 's'")
    }

    private fun withPairs(): SQLiteDatabase = withTransactions().apply {
        for (id in listOf("s", "t", "v")) insertTransaction(id)
    }

    private fun relation(from: String, to: String, kind: String) =
        "INSERT INTO transaction_relations VALUES ('$from', '$to', '$kind')"

    @Test
    fun aRelationHasAKnownKindAndTwoStoredTransactions() {
        val db = withPairs()
        for (kind in listOf("FEE", "REFUND", "REVERSAL")) {
            db.execSQL(relation("t", "s", kind))
            db.execSQL("DELETE FROM transaction_relations")
            db.execSQL(relation("s", "t", kind))
            db.execSQL("DELETE FROM transaction_relations")
        }
        db.refuses(relation("s", "t", "OTHER"))
        db.refuses("INSERT INTO transaction_relations VALUES ('s', 't', NULL)")
        db.refuses("INSERT INTO transaction_relations VALUES (NULL, 't', 'FEE')")
        db.refuses("INSERT INTO transaction_relations VALUES ('s', NULL, 'FEE')")
        db.refuses(relation("s", "unknown", "FEE"))
        db.refuses(relation("unknown", "s", "FEE"))
        db.refuses(relation("s", "s", "FEE"))
    }

    @Test
    fun aRelatedPairIsStoredInTheOrderOfItsIds() {
        val db = withPairs()
        db.refuses(relation("t", "s", "RELATED"))
        db.execSQL(relation("s", "t", "RELATED"))
    }

    @Test
    fun twoTransactionsHaveAtMostOneRelation() {
        val db = withPairs()
        db.execSQL(relation("s", "t", "FEE"))
        db.refuses(relation("s", "t", "FEE"))
        db.refuses(relation("s", "t", "REFUND"))
        db.refuses(relation("t", "s", "FEE"))
        db.refuses(relation("t", "s", "REVERSAL"))
        db.execSQL(relation("t", "v", "FEE"))
        db.execSQL(relation("v", "s", "REFUND"))
    }

    @Test
    fun aRelatedTransactionCannotBeDeleted() {
        val db = withPairs()
        db.execSQL(relation("s", "t", "FEE"))
        db.refuses("DELETE FROM transactions WHERE id = 's'")
        db.refuses("DELETE FROM transactions WHERE id = 't'")
    }

    private fun SQLiteDatabase.strings(sql: String, column: String): List<String> = rawQuery(sql, null).use {
        buildList { while (it.moveToNext()) add(it.getString(it.getColumnIndexOrThrow(column)).orEmpty()) }
    }

    private fun SQLiteDatabase.indexes(table: String): List<List<String>> =
        strings("PRAGMA index_list($table)", "name").map { strings("PRAGMA index_info($it)", "name") }

    /** Without one, deleting an account, card, currency or transaction would scan the whole table. */
    @Test
    fun everyForeignKeyOfTheNewTablesHasAnIndex() {
        val db = helper.writableDatabase
        for (table in listOf("transactions", "transaction_events", "transaction_relations")) {
            val keys = db.rawQuery("PRAGMA foreign_key_list($table)", null).use {
                buildList { while (it.moveToNext()) add(it.getInt(0) to it.getString(3)) }
            }.groupBy({ it.first }, { it.second }).values
            assertTrue(table, keys.isNotEmpty())
            for (key in keys) {
                assertTrue("$table $key", db.indexes(table).any { it.take(key.size) == key })
            }
        }
    }

    @Test
    fun thereIsOneRecordOfProcessing() {
        val db = helper.writableDatabase
        db.execSQL("INSERT INTO processing VALUES (1, 1, x'00')")
        db.refuses("INSERT INTO processing VALUES (1, 1, x'00')")
        db.refuses("INSERT INTO processing VALUES (2, 1, x'00')")
        db.refuses("UPDATE processing SET id = 2")
        db.refuses("UPDATE processing SET revision = NULL")
        db.refuses("UPDATE processing SET payload = NULL")
    }

    @Test
    fun thereIsOneMarkOfAnUnmadeSwitch() {
        val db = helper.writableDatabase
        db.execSQL("INSERT INTO unmade_switch VALUES (1)")
        db.refuses("INSERT INTO unmade_switch VALUES (1)")
        db.refuses("INSERT INTO unmade_switch VALUES (2)")
    }

    @Test
    fun anEventSavedByHandIsNotedOnce() {
        val db = helper.writableDatabase
        db.execSQL("INSERT INTO manual_events VALUES ('event')")
        db.refuses("INSERT INTO manual_events VALUES ('event')")
        db.refuses("INSERT INTO manual_events VALUES (NULL)")
    }

    @Test
    fun anEventHasOneDecisionInAKnownState() {
        val db = helper.writableDatabase
        for (state in listOf("WAITING", "UNCERTAIN", "TASK", "UNMATCHED", "PROBLEM", "DONE")) {
            db.execSQL("INSERT INTO event_decisions VALUES ('$state', '$state', 1, x'00')")
        }
        db.refuses("INSERT INTO event_decisions VALUES ('DONE', 'DONE', 1, x'00')")
        db.refuses("INSERT INTO event_decisions VALUES ('x', 'done', 1, x'00')")
        db.refuses("INSERT INTO event_decisions VALUES ('x', NULL, 1, x'00')")
        db.refuses("INSERT INTO event_decisions VALUES (NULL, 'DONE', 1, x'00')")
        assertTrue(listOf("state") in db.indexes("event_decisions"))
    }

    @Test
    fun theOrderOfTheListIsIndexed() {
        val indexes = helper.writableDatabase.indexes("transactions")
        assertTrue(listOf("day", "occurred_at", "id") in indexes)
        assertTrue(listOf("review", "day", "occurred_at", "id") in indexes)
    }
}
