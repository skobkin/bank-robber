package skobkin.bankrobber.ui.finance

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.ReadOnlyCatalogException

/**
 * In memory. As in the real one, changes run one after another and all or nothing. Unlike there, a
 * change runs on the caller's thread and can be cancelled, and a failed one leaves [state] as it is.
 */
class FakeFinanceRepository(initial: FinanceCatalog = FinanceCatalog()) : FinanceRepository {
    private val mutableState = MutableStateFlow<FinanceState>(FinanceState.Loading)
    override val state = mutableState.asStateFlow()
    private val mutex = Mutex()

    /** What [open] and [retry] find. */
    var stored: FinanceState = FinanceState.Ready(initial)

    /** Thrown by [update] after the transform, so that nothing is changed. */
    var updateFailure: Exception? = null
    var resetFailure: Exception? = null

    /** What [reset] ends with. */
    var afterReset: FinanceState = FinanceState.Ready(FinanceCatalog())

    /** While set, [update] and [retry] wait for it. */
    var gate: CompletableDeferred<Unit>? = null

    var updates = 0
        private set
    var retries = 0
        private set
    var resets = 0
        private set

    val catalog: FinanceCatalog get() = (state.value as FinanceState.Ready).catalog

    /** A change made elsewhere, without counting as an update. */
    fun replace(catalog: FinanceCatalog) {
        stored = FinanceState.Ready(catalog)
        mutableState.value = stored
    }

    override suspend fun open() {
        if (mutableState.value == FinanceState.Loading) mutableState.value = stored
    }

    override suspend fun update(transform: (FinanceCatalog) -> FinanceCatalog) {
        mutex.withLock {
            updates++
            gate?.await()
            open()
            val current = state.value as? FinanceState.Ready ?: error("The storage is unavailable")
            if (current.readOnly) throw ReadOnlyCatalogException()
            val next = transform(current.catalog)
            updateFailure?.let { throw it }
            replace(next)
        }
    }

    override suspend fun retry() {
        retries++
        gate?.await()
        mutableState.value = stored
    }

    override suspend fun reset() {
        resets++
        resetFailure?.let { throw it }
        stored = afterReset
        mutableState.value = stored
    }
}
