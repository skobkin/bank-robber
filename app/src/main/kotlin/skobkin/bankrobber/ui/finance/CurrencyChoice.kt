package skobkin.bankrobber.ui.finance

import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.CurrencyTemplate

/** What was chosen for an account: a stored currency, or an ISO entry that is stored with it. */
sealed interface CurrencyChoice {
    data class Stored(val id: CurrencyId) : CurrencyChoice
    data class Template(val template: CurrencyTemplate) : CurrencyChoice
}
