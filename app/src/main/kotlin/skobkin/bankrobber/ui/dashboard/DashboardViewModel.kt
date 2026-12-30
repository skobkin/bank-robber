package skobkin.bankrobber.ui.dashboard

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.R
import skobkin.bankrobber.ui.ActionViewModel
import java.io.File

class DashboardViewModel(val container: AppContainer, private val financeFile: File) : ActionViewModel() {
    /** Whether there is financial data at all; null until that was looked up. */
    var financeData: Boolean? by mutableStateOf(null)
        private set

    /** Looking at the dashboard must not create the data, so the file is looked for first. */
    fun checkProcessing() {
        viewModelScope.launch {
            val exists = withContext(Dispatchers.IO) { financeFile.exists() }
            // The outcomes are in the states. The catalog says whether anything is on.
            if (exists) {
                container.finance.open()
                container.processing.open()
            }
            financeData = exists
        }
    }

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
