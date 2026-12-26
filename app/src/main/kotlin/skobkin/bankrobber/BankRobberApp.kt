package skobkin.bankrobber

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import skobkin.bankrobber.capture.CaptureHost
import skobkin.bankrobber.capture.ListenerMonitor
import skobkin.bankrobber.capture.NotificationRecorder
import skobkin.bankrobber.diagnostics.FileIssueLog
import skobkin.bankrobber.settings.FileSettingsRepository
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.storage.SqliteEventRepository
import skobkin.bankrobber.storage.SqliteFinanceRepository
import skobkin.bankrobber.storage.SqliteTransactionRepository
import java.io.File

/** The system starts this process for the listener alone, so nothing here may depend on the UI. */
class BankRobberApp : Application(), CaptureHost {
    lateinit var container: AppContainer
        private set
    override lateinit var recorder: NotificationRecorder
        private set
    override lateinit var listenerMonitor: ListenerMonitor
        private set

    override fun onCreate() {
        super.onCreate()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val issues = FileIssueLog(File(noBackupFilesDir, "issues.json"), scope)
        val settings = FileSettingsRepository(File(noBackupFilesDir, "settings.json"), issues, scope)
        val events = SqliteEventRepository(this, scope)
        listenerMonitor = ListenerMonitor(this)
        recorder = NotificationRecorder(settings.settings, events, issues, scope)
        // One store, so that transactions are written against the latest catalog.
        val store = FinanceStore(this)
        val finance = SqliteFinanceRepository(store)
        val transactions = SqliteTransactionRepository(store)
        container = AppContainer(settings, events, finance, transactions, listenerMonitor, issues)
    }
}
