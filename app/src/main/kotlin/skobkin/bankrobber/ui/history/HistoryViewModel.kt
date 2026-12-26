package skobkin.bankrobber.ui.history

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import skobkin.bankrobber.AppContainer
import skobkin.bankrobber.R
import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.ui.ActionViewModel

private const val PACKAGES = "filterPackages"
private const val TYPE = "filterType"

// Long enough to go and compare a record with the source app without the screens reloading.
private const val HISTORY_TIMEOUT_MILLIS = 60_000L

class HistoryViewModel(
    private val container: AppContainer,
    private val saved: SavedStateHandle,
) : ActionViewModel() {
    // The replay expires with the subscription: a stale "complete" snapshot must not become the
    // basis of an export review, and decrypted records are not kept while nothing shows them.
    val history = container.events.history
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(stopTimeoutMillis = HISTORY_TIMEOUT_MILLIS, replayExpirationMillis = 0),
            HistorySnapshot(),
        )

    val filter = combine(
        saved.getStateFlow(PACKAGES, emptyArray<String>()),
        saved.getStateFlow<String?>(TYPE, null),
    ) { packages, type ->
        EventFilter(packages.toSet(), type?.let(EventType::valueOf))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, currentFilter())

    private fun currentFilter() = EventFilter(
        saved.get<Array<String>>(PACKAGES).orEmpty().toSet(),
        saved.get<String>(TYPE)?.let(EventType::valueOf),
    )

    fun setPackages(packages: Set<String>) {
        saved[PACKAGES] = packages.toTypedArray()
    }

    fun setType(type: EventType?) {
        saved[TYPE] = type?.name
    }

    val status = container.events.status

    /** For the warning before everything is deleted. Never opens the finance storage. */
    suspend fun linkedEvents(): Int? = container.transactions.linkedEvents()

    fun retry() = retryStorage(container.events)

    fun deleteAll() = action(R.string.failed_clear) { container.events.deleteAll() }
}
