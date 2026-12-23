package skobkin.bankrobber.ui.finance.institutions

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CardDetails
import skobkin.bankrobber.finance.CardId
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.settings.SettingsRepository

internal val BANK = InstitutionId.random()
internal val TOKENS = CurrencyId.random()
internal val MAIN = AccountId.random()
internal val SAVINGS = AccountId.random()
internal val DEBIT = CardId.random()

internal val EUR = IsoCurrencies.find("EUR")!!

/** Example Bank with two accounts in a custom currency and a card linked to the first one. */
internal fun sample(): FinanceCatalog = FinanceCatalog()
    .addCustomCurrency(TOKENS, CurrencyDetails("TOK", "Example Token", precision = 2))
    .addInstitution(BANK, "Example Bank", "Main bank")
    .addAccount(MAIN, BANK, AccountDetails("Main", TOKENS))
    .addAccount(SAVINGS, BANK, AccountDetails("Savings", TOKENS))
    .addCard(DEBIT, BANK, CardDetails("Debit", "0042", setOf(MAIN)))

/** As after the process was recreated: the same values in a new handle. */
internal fun SavedStateHandle.restored() = SavedStateHandle(keys().associateWith { get<Any>(it) })

internal class FakeSettingsRepository(initial: AppSettings = AppSettings()) : SettingsRepository {
    private val mutable = MutableStateFlow<AppSettings?>(initial)
    override val settings = mutable.asStateFlow()

    override suspend fun update(transform: (AppSettings) -> AppSettings): Boolean {
        mutable.value = transform(mutable.value!!)
        return true
    }
}
