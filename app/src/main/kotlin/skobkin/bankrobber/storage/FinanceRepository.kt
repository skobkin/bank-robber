package skobkin.bankrobber.storage

import kotlinx.coroutines.flow.StateFlow
import skobkin.bankrobber.finance.FinanceCatalog

sealed interface FinanceState {
    /** Not opened yet. */
    data object Loading : FinanceState

    /** Nothing can be shown. The stored data was left as it is. */
    data class Unavailable(val problem: StorageProblem) : FinanceState

    data class Ready(
        val catalog: FinanceCatalog,
        /**
         * Stored records missing from [catalog] because they, or records they refer to, cannot be
         * read, plus cards that only their links still name. All that is stored is kept, and the
         * catalog cannot be changed while there are any.
         */
        val unreadable: Int = 0,
    ) : FinanceState {
        val readOnly: Boolean get() = unreadable > 0
    }
}

/** The catalog has unreadable records, so a change might be based on missing data. */
class ReadOnlyCatalogException : IllegalStateException("The catalog has unreadable records")

/** Independent of [EventRepository]: neither shares its file, key or failures. All functions are main-safe. */
interface FinanceRepository {
    val state: StateFlow<FinanceState>

    /** Opens the storage unless that was done before. The outcome is in [state]. */
    suspend fun open()

    /**
     * Replaces the last committed catalog by the result of [transform] and returns once that is
     * durable. Calls run one after another. If this throws, [state] shows what is really stored.
     * Normally nothing was changed, which is certain for exceptions of [transform] and for
     * [ReadOnlyCatalogException], but a commit that failed ambiguously may have been saved.
     */
    suspend fun update(transform: (FinanceCatalog) -> FinanceCatalog)

    /** Reads everything again. */
    suspend fun retry()

    /** Deletes all financial data and its key, readable or not. */
    suspend fun reset()
}
