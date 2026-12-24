package skobkin.bankrobber.ui.finance

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.SqliteFinanceRepository
import java.io.File

@RunWith(AndroidJUnit4::class)
class FinanceReadOnlyTest : FinanceUiTest() {
    @Test
    fun unreadableRecordMakesTheCatalogReadOnlyAndIsKept() {
        val institution = InstitutionId.random()
        val account = AccountId.random()
        seed {
            it.addInstitution(institution, "Example Bank", "Synthetic notes")
                .account(account, institution, "Everyday", "EUR")
                .addCard(CardId.random(), institution, CardDetails("Travel", aliases = listOf("*0042"), notes = "Card notes"))
        }
        val file = File(app.noBackupFilesDir, "finance.db")
        damage(file, account)
        val bytes = file.readBytes()

        openFinance()
        awaitText("Financial data is read-only")
        awaitText("1 financial record cannot be read.")
        awaitText("Readable: 0 accounts, 1 card")
        node(hasContentDescription("Add institution")).assertIsNotEnabled()

        tap("Example Bank")
        awaitText("No readable accounts.")
        awaitText("Travel")
        for (action in listOf("Edit", "Add account", "Add card", "Choose apps", "Archive", "Delete")) {
            node(hasText(action) and hasClickAction()).assertIsNotEnabled()
        }

        tap("Travel")
        // Legible, so not disabled, while nothing can be saved.
        for (label in listOf("Name", "Last four digits (optional)", "Alias 1", "Notes (optional)")) {
            node(hasText(label)).assertIsEnabled()
            // Without a text action it cannot be edited.
            rule.onNode(field(label)).assertDoesNotExist()
        }
        for (action in listOf("Save", "Archive", "Delete")) {
            node(hasText(action) and hasClickAction()).assertIsNotEnabled()
        }

        assertArrayEquals(bytes, file.readBytes())
    }

    /** Changes the last byte of the account's payload, so that it no longer authenticates. */
    private fun damage(file: File, account: AccountId) = runBlocking {
        val finance = container.finance as SqliteFinanceRepository
        finance.close()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val arguments = arrayOf(account.value)
            val payload = db.rawQuery("SELECT payload FROM accounts WHERE id = ?", arguments).use {
                check(it.moveToFirst())
                it.getBlob(0)
            }
            payload[payload.lastIndex] = (payload.last().toInt() xor 1).toByte()
            db.execSQL("UPDATE accounts SET payload = ? WHERE id = ?", arrayOf<Any>(payload, account.value))
        }
        finance.retry()
        assertEquals(1, (finance.state.value as FinanceState.Ready).unreadable)
    }
}
