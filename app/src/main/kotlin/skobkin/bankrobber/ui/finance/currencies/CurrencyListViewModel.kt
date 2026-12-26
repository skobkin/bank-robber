package skobkin.bankrobber.ui.finance.currencies

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceRepository
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.FinanceViewModel

/** The dialog that a tap on delete leads to. */
sealed interface CurrencyDeletion {
    data class Confirm(val id: CurrencyId) : CurrencyDeletion

    /** Accounts use the currency. */
    data class Blocked(val id: CurrencyId) : CurrencyDeletion

    /** Transactions use the currency, which is only found when the deletion is tried. */
    data class Used(val id: CurrencyId, val violation: Violation.UsedByTransactions) : CurrencyDeletion
}

class CurrencyListViewModel(finance: FinanceRepository) : FinanceViewModel(finance) {
    var deletion: CurrencyDeletion? by mutableStateOf(null)
        private set

    fun askDelete(id: CurrencyId) {
        val catalog = (state.value as? FinanceState.Ready)?.catalog ?: return
        deletion =
            if (catalog.accountsIn(id).isEmpty()) CurrencyDeletion.Confirm(id) else CurrencyDeletion.Blocked(id)
    }

    fun confirmDelete() {
        val id = (deletion as? CurrencyDeletion.Confirm)?.id ?: return
        if (busy) return
        deletion = null
        change(
            R.string.currency_failed_delete,
            onViolation = {
                if (it is Violation.CurrencyInUse) deletion = CurrencyDeletion.Blocked(id)
                if (it is Violation.UsedByTransactions) deletion = CurrencyDeletion.Used(id, it)
            },
        ) { it.deleteCurrency(id) }
    }

    fun dismiss() {
        deletion = null
    }
}
