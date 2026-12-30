package skobkin.bankrobber.ui.finance.rules

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.SaveAs
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionId
import skobkin.bankrobber.storage.NewEvidence
import skobkin.bankrobber.storage.TransactionEdit
import skobkin.bankrobber.ui.finance.transactions.EditorStatus
import skobkin.bankrobber.ui.finance.transactions.EditorTarget
import skobkin.bankrobber.ui.finance.transactions.TransactionEditorViewModel
import java.io.File

/** The check of a notification and the handoff to the editor leave both databases as they were. */
@RunWith(AndroidJUnit4::class)
class RuleHandoffNoWritesTest : RuleEditorUiTest() {
    /** Every row of every table, to be compared as a whole. */
    private fun rows(name: String): List<String> {
        val path = File(app.noBackupFilesDir, name).path
        return SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            fun <T> Cursor.map(read: (Cursor) -> T) = use { buildList { while (moveToNext()) add(read(this@map)) } }
            val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name", null)
                .map { it.getString(0) }
            tables.flatMap { table ->
                db.rawQuery("SELECT rowid, * FROM $table ORDER BY rowid", null).map { row ->
                    table + (0 until row.columnCount).joinToString(prefix = "|", separator = "|") { column ->
                        if (row.getType(column) == Cursor.FIELD_TYPE_BLOB) {
                            row.getBlob(column).joinToString("") { "%02x".format(it) }
                        } else {
                            row.getString(column).orEmpty()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun checkingAndHandingOverWritesNothing() {
        seedBank()
        save(cardPurchase())
        val event = record(PURCHASE)
        runBlocking {
            val linked = Transaction(TransactionId.random(), createdAt = 0, editedAt = 0, review = Review.DRAFT)
            val evidence = setOf(NewEvidence(event, emptySet()))
            container.transactions.save(TransactionEdit(linked, null, SaveAs.DRAFT, evidence = evidence))
        }
        val finance = rows("finance.db")
        val events = rows("events.db")
        assertTrue(finance.any { it.startsWith("rules|") })
        assertTrue(events.isNotEmpty())

        lateinit var check: RuleCheckViewModel
        rule.runOnUiThread {
            check = RuleCheckViewModel(
                event,
                container.finance,
                container.rules,
                container.events,
                container.transactions,
                container.lookups,
                container.proposals,
            )
            check.refresh()
        }
        awaitThat { !check.reading && check.check is CheckState.Ready }
        rule.runOnUiThread { check.create() }
        awaitThat { check.token != null }
        lateinit var editor: TransactionEditorViewModel
        rule.runOnUiThread {
            editor = TransactionEditorViewModel(
                container.finance,
                container.transactions,
                container.events,
                SavedStateHandle(),
                EditorTarget.New(event, check.token),
                '.',
                proposals = container.proposals,
            )
        }
        awaitThat { editor.status == EditorStatus.READY }

        assertNotNull(editor.editing?.form?.values?.primary?.accountId)
        assertEquals("1250.5", editor.editing?.form?.primary?.text)
        assertEquals(finance, rows("finance.db"))
        assertEquals(events, rows("events.db"))
    }
}
