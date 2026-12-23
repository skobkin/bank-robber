package skobkin.bankrobber.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Base for view models whose actions may fail; failures surface as [error]. */
abstract class ActionViewModel : ViewModel() {
    @get:StringRes
    var error: Int? by mutableStateOf(null)
        private set

    fun clearError() {
        error = null
    }

    // The exception is dropped on purpose: its message may quote user data.
    protected fun action(@StringRes failure: Int, block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = failure
            }
        }
    }
}
