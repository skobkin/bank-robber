package skobkin.bankrobber.ui.finance

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.RuleViolation
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.ui.ActionViewModel

/** Base of the finance screens. Opens the storage on creation. */
abstract class FinanceViewModel(protected val finance: FinanceRepository) : ActionViewModel() {
    val state: StateFlow<FinanceState> = finance.state

    /** True while a change, retry or reset runs. Further ones are ignored until then. */
    var busy by mutableStateOf(false)
        private set

    /** Rises with every refused change, so that a form can point at the same fault once more. */
    var refusals by mutableIntStateOf(0)
        private set

    init {
        action(R.string.finance_failed_open) { finance.open() }
    }

    fun canChange(state: FinanceState.Ready): Boolean = !busy && !state.readOnly

    /** Reports a problem that is still there as a failure, so that the tap has a visible outcome. */
    fun retry() = exclusive(R.string.finance_failed_retry) {
        finance.retry()
        val now = finance.state.value
        check(now is FinanceState.Ready && !now.readOnly)
    }

    fun reset() = exclusive(R.string.finance_failed_reset) {
        finance.reset()
        // The data is gone by now, so this is not a failed erase.
        if (finance.state.value !is FinanceState.Ready) error = R.string.finance_erased_not_opened
    }

    /**
     * Applies [transform] to the committed catalog. A refusal by the catalog rules goes to
     * [onViolation], other failures to [error]; [onDone] runs only after the change was saved.
     */
    protected fun change(
        @StringRes failure: Int,
        onViolation: (Violation) -> Unit,
        onDone: () -> Unit = {},
        transform: (FinanceCatalog) -> FinanceCatalog,
    ) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                // Outside of the failure handling: the change is saved by then.
                if (save(failure, onViolation, transform)) onDone()
            } finally {
                busy = false
            }
        }
    }

    private suspend fun save(
        @StringRes failure: Int,
        onViolation: (Violation) -> Unit,
        transform: (FinanceCatalog) -> FinanceCatalog,
    ): Boolean {
        try {
            finance.update(transform)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuleViolation) {
            refusals++
            onViolation(e.violation)
        } catch (_: NotWritableException) {
            error = R.string.finance_failed_not_writable
        } catch (_: ReadOnlyCatalogException) {
            error = R.string.finance_failed_read_only
        } catch (_: Exception) {
            // Dropped like in [action]: its message may quote user data.
            error = failure
        }
        return false
    }

    /**
     * Whether [transform] would change [catalog], which stores some texts in another form than they were
     * typed. What it refuses counts as a change: that is not stored either.
     */
    protected fun wouldChange(catalog: FinanceCatalog, transform: (FinanceCatalog) -> FinanceCatalog): Boolean = try {
        transform(catalog) != catalog
    } catch (_: RuleViolation) {
        true
    }

    /** For what a form refuses itself, without trying the change. */
    protected fun countRefusal() {
        refusals++
    }

    /** Runs [block] unless another change, retry or reset is running. */
    protected fun exclusive(@StringRes failure: Int, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        action(failure) {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }
}
