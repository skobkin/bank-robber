package skobkin.bankrobber.ui.finance.currencies

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.AccountId
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.EntityKind
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.RuleViolation
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

class CurrencyListViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val bank = InstitutionId.random()
    private val used = CurrencyId.random()
    private val unused = CurrencyId.random()
    private val account = AccountId.random()
    private val catalog = FinanceCatalog()
        .addInstitution(bank, "Example Bank", null)
        .addCustomCurrency(used, CurrencyDetails("PTS", "Points", null, 0))
        .addCustomCurrency(unused, CurrencyDetails("MILES", "Miles", null, 0))
        .addAccount(account, bank, AccountDetails("Bonus", used))
    private val repository = FakeFinanceRepository(catalog)
    // Lazy: the main dispatcher is replaced only after this class is constructed.
    private val model by lazy { CurrencyListViewModel(repository) }

    @Test
    fun deletionIsConfirmedFirst() {
        model.askDelete(unused)
        assertEquals(CurrencyDeletion.Confirm(unused), model.deletion)
        assertEquals(0, repository.updates)
        model.confirmDelete()
        assertNull(model.deletion)
        assertEquals(setOf(used), repository.catalog.currencies.keys)
    }

    @Test
    fun usedCurrencyShowsTheBlockersInstead() {
        model.askDelete(used)
        assertEquals(CurrencyDeletion.Blocked(used), model.deletion)
        model.dismiss()
        assertNull(model.deletion)
        assertEquals(0, repository.updates)
    }

    @Test
    fun accountAddedBeforeTheConfirmationBlocks() {
        model.askDelete(unused)
        repository.replace(catalog.addAccount(AccountId.random(), bank, AccountDetails("Trips", unused)))
        model.confirmDelete()
        assertEquals(CurrencyDeletion.Blocked(unused), model.deletion)
        assertNull(model.error)
    }

    @Test
    fun aCurrencyThatTransactionsUseSaysSo() {
        val refused = Violation.UsedByTransactions(EntityKind.CURRENCY, 2)
        repository.updateFailure = RuleViolation(refused)
        model.askDelete(unused)
        model.confirmDelete()
        assertEquals(CurrencyDeletion.Used(unused, refused), model.deletion)
        assertNull(model.error)
    }

    @Test
    fun currencyThatIsGoneIsNoError() {
        model.askDelete(unused)
        repository.replace(catalog.deleteCurrency(unused))
        model.confirmDelete()
        assertNull(model.deletion)
        assertNull(model.error)
    }

    @Test
    fun readOnlyCatalogIsNotChanged() {
        repository.stored = FinanceState.Ready(catalog, unreadable = 1)
        val state = model.state.value as FinanceState.Ready
        assertEquals(false, model.canChange(state))
        model.askDelete(unused)
        model.confirmDelete()
        assertEquals(R.string.finance_failed_read_only, model.error)
        assertEquals(catalog, (model.state.value as FinanceState.Ready).catalog)
    }
}
