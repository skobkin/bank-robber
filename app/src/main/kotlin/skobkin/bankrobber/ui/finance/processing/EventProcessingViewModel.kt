package skobkin.bankrobber.ui.finance.processing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.ProcessingRepository

/** The decision about one notification, read again after every write. */
class EventProcessingViewModel(
    private val eventId: String,
    private val finance: FinanceRepository,
    private val processing: ProcessingRepository,
    changes: StateFlow<Long>,
) : ViewModel() {
    val processingState = processing.state

    /** Null until that was read. */
    var decision: DecisionLookup? by mutableStateOf(null)
        private set

    var failed by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch { changes.collect { load() } }
    }

    private suspend fun load() {
        try {
            processing.open()
            decision = processing.decision(eventId)
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            decision = null
            // Without the financial data there is nothing to add to what the screen says of it.
            failed = finance.state.value is FinanceState.Ready
        }
    }
}
