package skobkin.bankrobber

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import skobkin.bankrobber.capture.CaptureHost
import skobkin.bankrobber.capture.ListenerMonitor
import skobkin.bankrobber.capture.NotificationRecorder
import skobkin.bankrobber.diagnostics.FileIssueLog
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.finance.transactions.NoLookupSource
import skobkin.bankrobber.processing.JobGate
import skobkin.bankrobber.processing.ProcessingJobService
import skobkin.bankrobber.processing.Processor
import skobkin.bankrobber.processing.SignallingProcessing
import skobkin.bankrobber.settings.FileSettingsRepository
import skobkin.bankrobber.storage.FinanceStore
import skobkin.bankrobber.storage.SqliteEventRepository
import skobkin.bankrobber.storage.SqliteFinanceRepository
import skobkin.bankrobber.storage.SqliteProcessingRepository
import skobkin.bankrobber.storage.SqliteRuleRepository
import skobkin.bankrobber.storage.SqliteTransactionRepository
import skobkin.bankrobber.storage.optIn
import java.io.File

/** The system starts this process for the listener alone, so nothing here may depend on the UI. */
open class BankRobberApp : Application(), CaptureHost {
    lateinit var container: AppContainer
        private set
    final override lateinit var recorder: NotificationRecorder
        private set
    final override lateinit var listenerMonitor: ListenerMonitor
        private set
    internal lateinit var jobGate: JobGate
        private set

    final override fun onCreate() {
        super.onCreate()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val issues = FileIssueLog(File(noBackupFilesDir, "issues.json"), scope)
        val settings = FileSettingsRepository(File(noBackupFilesDir, "settings.json"), issues, scope)
        // Made last, and told of everything only after that: all of it happens on this thread.
        lateinit var processor: Processor
        val events = SqliteEventRepository(this, scope, onDeleted = { processor.deleted() })
        listenerMonitor = ListenerMonitor(this) { processor.recover() }
        recorder = NotificationRecorder(settings.settings, events, issues, scope, { processor.signal() })
        // One store, so that transactions and rules are written against the latest catalog.
        val store = FinanceStore(this)
        val finance = SqliteFinanceRepository(store, events)
        val transactions = SqliteTransactionRepository(store)
        val rules = SqliteRuleRepository(store)
        val lookups = lookupSource()
        val processing = SqliteProcessingRepository(store, events, lookups)
        jobGate = JobGate(ProcessingJobService.platform(this), File(noBackupFilesDir, "job-runs"))
        val databaseFile = FinanceStore.databaseFile(this)
        processor = Processor(
            processing,
            events,
            finance,
            rules,
            lookups,
            store.changes,
            { optIn(databaseFile) },
            jobGate,
            scope,
        )
        container = AppContainer(
            settings,
            events,
            finance,
            transactions,
            rules,
            listenerMonitor,
            issues,
            lookups,
            SignallingProcessing(processing, processor),
            processor,
        )
        processor.recover()
        // A job may be about to start this process; scheduling one now could stop it.
        scope.launch {
            delay(JOB_HOLD_MILLIS)
            jobGate.release()
        }
    }

    /** Overridden only by the device tests, which bring a filled source. */
    protected open fun lookupSource(): LookupSource = NoLookupSource

    private companion object {
        const val JOB_HOLD_MILLIS = 10_000L
    }
}
