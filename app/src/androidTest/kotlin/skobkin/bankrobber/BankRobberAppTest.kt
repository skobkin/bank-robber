package skobkin.bankrobber

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.capture.RawNotification
import skobkin.bankrobber.capture.assembleEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.storage.SqliteFinanceRepository

/** The application as it is wired. */
@RunWith(AndroidJUnit4::class)
class BankRobberAppTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BankRobberApp
    private val container get() = app.container
    private val database = FinanceStore.databaseFile(app)

    init {
        // Never delete the data of a collecting install.
        check(app.packageName.endsWith(".devicetest")) { "Not the device test build" }
    }

    @After
    fun tearDown() = runBlocking {
        container.events.deleteAll()
        container.settings.update { AppSettings() }
        Unit
    }

    /** Somebody who never turned background processing on. */
    @Test
    fun aRecordedNotificationCreatesNoFinanceDatabaseWithoutOptIn() = runBlocking {
        withTimeout(60_000) {
            container.events.deleteAll()
            (container.finance as SqliteFinanceRepository).close()
            SQLiteDatabase.deleteDatabase(database)
            // Forgets what was found before the database went.
            container.processor.switched()
            container.settings.update { AppSettings(true, setOf(APP)) }

            app.recorder.record(APP) { stamp ->
                assembleEvent(RAW, EventType.POSTED, stamp, appLabel = null)
            }
            container.events.status.first { it.eventCount > 0 }
            val rest = CompletableDeferred<Unit>()
            app.jobGate.onStartJob { rest.complete(Unit) }
            rest.await()

            assertFalse(database.exists())
        }
    }

    private companion object {
        const val APP = "com.example.bank"
        val RAW = RawNotification(
            packageName = APP, key = "0|$APP|1|null|10001", notificationId = 1, tag = null, groupKey = null,
            group = null, channelId = null, flags = 0, category = null, postTime = 1, notificationWhen = 2,
            tickerText = null, extras = null,
        )
    }
}
