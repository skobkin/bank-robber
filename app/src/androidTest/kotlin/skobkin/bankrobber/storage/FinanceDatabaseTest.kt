package skobkin.bankrobber.storage

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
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
}
