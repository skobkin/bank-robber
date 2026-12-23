package skobkin.bankrobber

import skobkin.bankrobber.capture.ListenerStatus
import skobkin.bankrobber.diagnostics.IssueLog
import skobkin.bankrobber.settings.SettingsRepository
import skobkin.bankrobber.storage.EventRepository

/** Process-wide dependencies, created once by the application. */
class AppContainer(
    val settings: SettingsRepository,
    val events: EventRepository,
    val listener: ListenerStatus,
    val issues: IssueLog,
)
