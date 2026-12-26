package skobkin.bankrobber.ui.finance.transactions

import androidx.lifecycle.SavedStateHandle
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.SortKey
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.TransactionQuery

/** What narrows the list besides its chip. */
data class ListSearch(
    val text: String = "",
    val account: AccountId? = null,
    /** Recorded local days as epoch days, both ends included. */
    val from: Long? = null,
    val to: Long? = null,
    val type: TransactionType? = null,
    val settlement: Settlement? = null,
) {
    val dated: Boolean get() = from != null || to != null

    val active: Boolean
        get() = text.isNotBlank() || account != null || dated || type != null || settlement != null

    /** True if rows that cannot be read cannot be told to match or not. */
    val needsContent: Boolean get() = text.isNotBlank() || type != null || settlement != null

    fun query(review: Review?) = TransactionQuery(
        review = review,
        account = account,
        // Undated entries are above every day, and one end alone still leaves them out.
        days = if (dated) (from ?: (Long.MIN_VALUE + 1))..(to ?: (SortKey.UNDATED_DAY - 1)) else null,
        type = type,
        settlement = settlement,
        text = text.trim(),
    )

    /** A range that would end before it starts is closed up at the end that was just chosen. */
    fun since(day: Long?) = copy(from = day, to = if (day != null && to != null && to < day) day else to)

    fun until(day: Long?) = copy(to = day, from = if (day != null && from != null && from > day) day else from)

    fun save(saved: SavedStateHandle) {
        saved[TEXT] = text
        saved[ACCOUNT] = account?.value
        saved[FROM] = from
        saved[TO] = to
        saved[TYPE] = type?.name
        saved[SETTLEMENT] = settlement?.name
    }

    override fun toString(): String = "ListSearch"

    companion object {
        private const val TEXT = "searchText"
        private const val ACCOUNT = "searchAccount"
        private const val FROM = "searchFrom"
        private const val TO = "searchTo"
        private const val TYPE = "searchType"
        private const val SETTLEMENT = "searchSettlement"

        fun restore(saved: SavedStateHandle) = ListSearch(
            text = saved.get<String>(TEXT).orEmpty(),
            account = saved.get<String>(ACCOUNT)?.let(::AccountId),
            from = saved[FROM],
            to = saved[TO],
            type = saved.get<String>(TYPE)?.let(TransactionType::valueOf),
            settlement = saved.get<String>(SETTLEMENT)?.let(Settlement::valueOf),
        )
    }
}
