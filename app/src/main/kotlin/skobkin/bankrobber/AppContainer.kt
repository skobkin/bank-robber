package skobkin.bankrobber

import skobkin.bankrobber.capture.ListenerStatus
import skobkin.bankrobber.diagnostics.IssueLog
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.settings.SettingsRepository
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.TransactionRepository

/** Process-wide dependencies, created once by the application. */
class AppContainer(
    val settings: SettingsRepository,
    val events: EventRepository,
    val finance: FinanceRepository,
    val transactions: TransactionRepository,
    val listener: ListenerStatus,
    val issues: IssueLog,
    val lookups: LookupSource,
)
