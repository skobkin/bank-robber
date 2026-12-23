package skobkin.bankrobber.ui.dashboard

import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.R
import skobkin.bankrobber.ui.ActionViewModel

class DashboardViewModel(val container: AppContainer) : ActionViewModel() {
    fun setCollectionEnabled(enabled: Boolean) = action(R.string.failed_collection) {
        // A failed save is reported through the issue log, which the dashboard shows.
        container.settings.update { it.copy(collectionEnabled = enabled) }
    }

    fun retryStorage() = action(R.string.failed_retry) { container.events.retry() }

    fun deleteAll() = action(R.string.failed_clear) { container.events.deleteAll() }
}
