package skobkin.bankrobber.ui.dashboard

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.R
import skobkin.bankrobber.ui.ActionViewModel

class DashboardViewModel(val container: AppContainer) : ActionViewModel() {
    fun setCollectionEnabled(enabled: Boolean) = action(R.string.failed_collection) {
        // A failed save is reported through the issue log, which the dashboard shows.
        container.settings.update { it.copy(collectionEnabled = enabled) }
    }

    fun retryStorage() = retryStorage(container.events)

    /** A problem may have passed unnoticed if nothing was recorded since. */
    fun recheckStorage() {
        if (container.events.status.value.problem != null) viewModelScope.launch { container.events.retry() }
    }

    fun deleteAll() = action(R.string.failed_clear) { container.events.deleteAll() }
}
