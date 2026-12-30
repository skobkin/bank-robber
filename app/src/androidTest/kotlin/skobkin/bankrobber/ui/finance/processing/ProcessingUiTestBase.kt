package skobkin.bankrobber.ui.finance.processing

import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import kotlinx.coroutines.runBlocking
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.storage.SqliteFinanceRepository
import skobkin.bankrobber.ui.finance.rules.RuleCheckUiTest

/** The bank of the rule tests with processing, as the real processor of the app does it. */
@OptIn(ExperimentalTestApi::class)
abstract class ProcessingUiTestBase : RuleCheckUiTest() {
    protected val processingState get() = container.processing.state.value

    protected val ready get() = processingState as ProcessingState.Ready

    protected fun count(state: DecisionState): Int =
        (processingState as? ProcessingState.Ready)?.counts?.get(state) ?: 0

    protected fun awaitCount(state: DecisionState, expected: Int) = awaitThat { count(state) == expected }

    private fun awaitIdle() {
        // The signal is taken up a moment after it is given.
        Thread.sleep(SETTLE)
        awaitThat { !container.processor.state.value.running }
    }

    protected fun change(transform: (ProcessingSettings) -> ProcessingSettings) {
        runBlocking { container.processing.change(transform) }
        awaitIdle()
    }

    protected fun turnOn() = change { it.copy(default = ProcessingMode.PREPARE) }

    /** As the recorder does it: the notification is stored, then the processor is told. */
    protected fun arrive(text: String): String {
        val id = record(text)
        container.processor.signal()
        awaitIdle()
        return id
    }

    /** A row that waits: recorded while on, and paused before anything told the processor of it. */
    protected fun waiting(text: String = "Something else"): String {
        turnOn()
        val id = record(text)
        change { it.copy(paused = true) }
        awaitCount(DecisionState.WAITING, 1)
        return id
    }

    protected fun decision(eventId: String): DecisionLookup =
        runBlocking { container.processing.decision(eventId) }

    protected fun state(eventId: String) = (decision(eventId) as? DecisionLookup.Found)?.state

    protected fun openProcessing() {
        tap(TITLE)
        await(hasText("Default"))
    }

    protected fun openList(name: String, count: Int) {
        openProcessing()
        tap("$name: $count")
    }

    protected fun choose(of: String, choice: String) =
        tap(hasContentDescription("$of: $choice") and hasClickAction())

    /** Changes the last byte of a payload, so that it no longer authenticates. */
    protected fun damageRow(table: String, column: String, id: String) = runBlocking {
        val finance = container.finance as SqliteFinanceRepository
        finance.close()
        SQLiteDatabase.openDatabase(FinanceStore.databaseFile(app).path, null, SQLiteDatabase.OPEN_READWRITE)
            .use { db ->
                val payload = db.rawQuery("SELECT payload FROM $table WHERE $column = ?", arrayOf(id)).use {
                    check(it.moveToFirst())
                    it.getBlob(0)
                }
                payload[payload.lastIndex] = (payload.last().toInt() xor 1).toByte()
                db.execSQL("UPDATE $table SET payload = ? WHERE $column = ?", arrayOf<Any>(payload, id))
            }
        finance.retry()
    }

    protected companion object {
        const val TITLE = "Background processing"
        const val BANK = "Example Bank"
        private const val SETTLE = 500L
    }
}
