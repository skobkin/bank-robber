package skobkin.bankrobber

import skobkin.bankrobber.capture.ListenerStatus
import skobkin.bankrobber.diagnostics.IssueLog
import skobkin.bankrobber.finance.transactions.LookupSource
import skobkin.bankrobber.processing.Processor
import skobkin.bankrobber.settings.SettingsRepository
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.RuleRepository
import skobkin.bankrobber.storage.TransactionRepository
import skobkin.bankrobber.ui.finance.transactions.Proposals

/** Process-wide dependencies, created once by the application. */
class AppContainer(
    val settings: SettingsRepository,
    val events: EventRepository,
    val finance: FinanceRepository,
    val transactions: TransactionRepository,
    val rules: RuleRepository,
    val listener: ListenerStatus,
    val issues: IssueLog,
    val lookups: LookupSource,
    /** Every change through it wakes the [processor]. */
    val processing: ProcessingRepository,
    /** Its state is what a screen shows of the work; [Processor.signal] after other changes by the owner. */
    val processor: Processor,
) {
    /** From a check of a notification to the editor. In memory only. */
    val proposals = Proposals()
}
