package skobkin.bankrobber.ui.finance.processing

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.StateFlow
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.processing.ProcessingMode
import skobkin.bankrobber.processing.ProcessingSettings
import skobkin.bankrobber.processing.ProcessorState
import skobkin.bankrobber.settings.SettingsRepository
import skobkin.bankrobber.storage.DamagedProcessingException
import skobkin.bankrobber.storage.EventsUnavailableException
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.ProcessingRepository
import skobkin.bankrobber.storage.ProcessingState
import skobkin.bankrobber.ui.finance.FinanceViewModel

/** The settings of background processing and what it is doing. Collection settings are only read. */
class ProcessingViewModel(
    finance: FinanceRepository,
    private val processing: ProcessingRepository,
    settings: SettingsRepository,
    val processor: StateFlow<ProcessorState>,
) : FinanceViewModel(finance) {
    val processingState = processing.state
    val appSettings = settings.settings

    /** A search for missed notifications was asked for. */
    var looking by mutableStateOf(false)
        private set

    init {
        action(R.string.processing_failed_open) { processing.open() }
    }

    fun setDefault(mode: ProcessingMode) = change { it.copy(default = mode) }

    /** A null [mode] inherits the default. */
    fun setOverride(id: InstitutionId, mode: ProcessingMode?) = change {
        it.copy(institutions = if (mode == null) it.institutions - id else it.institutions + (id to mode))
    }

    fun setPaused(paused: Boolean) = change { it.copy(paused = paused) }

    private fun change(transform: (ProcessingSettings) -> ProcessingSettings) =
        attempt(R.string.processing_failed_change, R.string.processing_refused_events) {
            processing.change(transform)
        }

    fun processPending() = attempt(R.string.processing_failed_action) { processing.processPending() }

    fun resetToOff() =
        attempt(R.string.processing_failed_action, R.string.processing_refused_reset) { processing.resetToOff() }

    fun lookForMissed() = attempt(R.string.processing_failed_action) {
        processing.lookForMissed()
        looking = true
    }

    fun ignoreMissed() = attempt(R.string.processing_failed_action) { processing.ignoreMissed() }

    /** Opens the storage again, for either of its problems. */
    fun retryProcessing() = attempt(R.string.finance_failed_retry) {
        finance.retry()
        processing.open()
        // As a retry of the financial data: a problem that is still there makes a failed tap.
        check(processing.state.value !is ProcessingState.Unavailable)
    }

    private fun attempt(
        @StringRes failure: Int,
        @StringRes noEvents: Int = failure,
        block: suspend () -> Unit,
    ) = exclusive(failure) {
        try {
            block()
        } catch (_: EventsUnavailableException) {
            error = noEvents
        } catch (_: DamagedProcessingException) {
            // The screen says so and offers the reset.
            error = failure
        }
    }
}
