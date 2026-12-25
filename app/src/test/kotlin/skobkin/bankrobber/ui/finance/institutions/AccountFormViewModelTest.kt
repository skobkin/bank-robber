package skobkin.bankrobber.ui.finance.institutions

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Account
import skobkin.bankrobber.finance.AccountDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.CurrencyChoice
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

class AccountFormViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val bankOnly = FinanceCatalog().addInstitution(BANK, "Example Bank", null)
    private val repository = FakeFinanceRepository(bankOnly)
    private val saved = SavedStateHandle()

    private fun create(handle: SavedStateHandle = saved) =
        AccountFormViewModel(repository, handle, AccountTarget.New(BANK))

    private fun edit(handle: SavedStateHandle = saved) =
        AccountFormViewModel(repository, handle, AccountTarget.Existing(MAIN))

    private val accounts: List<Account> get() = repository.catalog.accounts.values.toList()

    private fun AccountFormViewModel.fill() {
        setName("Everyday")
        pickCurrency(CurrencyChoice.Template(EUR))
    }

    @Test
    fun templateCurrencyIsStoredTogetherWithTheAccount() {
        val model = create()
        model.fill()
        model.save()
        assertEquals(1, repository.updates)
        val currency = repository.catalog.currencies.values.single()
        assertEquals("EUR", currency.code)
        assertEquals(currency.id, accounts.single().currencyId)
        assertEquals(model.id, accounts.single().id)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun templateOfAStoredCodeUsesTheStoredCurrency() {
        val stored = CurrencyId.random()
        repository.replace(bankOnly.useTemplate(EUR, stored))
        val model = create()
        model.fill()
        model.save()
        assertEquals(stored, accounts.single().currencyId)
        assertEquals(1, repository.catalog.currencies.size)
    }

    @Test
    fun missingCurrencyAndNameAreBothShownWithoutSaving() {
        val model = create()
        model.save()
        assertTrue(model.currencyMissing)
        assertEquals(Violation.NameBlank, model.violation)
        assertEquals(0, repository.updates)
        model.pickCurrency(CurrencyChoice.Template(EUR))
        assertFalse(model.currencyMissing)
        model.setName("Everyday")
        assertNull(model.violation)
    }

    @Test
    fun secondSaveDuringOrAfterTheFirstMakesOneAccount() {
        val model = create()
        model.fill()
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        model.save()
        model.save()
        gate.complete(Unit)
        model.save()
        assertEquals(1, repository.updates)
        assertEquals(1, accounts.size)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun restoredDraftIsSavedOnce() {
        create().fill()
        val restored = create(saved.restored())
        assertEquals(AccountForm("Everyday", CurrencyChoice.Template(EUR)), restored.form(repository.catalog))
        restored.save()
        val again = create(saved.restored())
        again.save()
        assertEquals(1, accounts.size)
        assertEquals(1, repository.catalog.currencies.size)
        assertEquals(restored.id, again.id)
        assertEquals(Outcome.SAVED, again.outcome)
    }

    /** The process may end after the state of the screen was written and before the form was left. */
    @Test
    fun formRestoredAfterItsSaveHasNothingToDiscard() {
        val first = create()
        first.fill()
        // Stored without the space.
        first.setName("Everyday ")
        val written = saved.restored()
        first.save()
        val restored = create(written)
        val currency = repository.catalog.currencies.values.single()
        assertEquals(AccountForm("Everyday ", CurrencyChoice.Stored(currency.id)), restored.form(repository.catalog))
        assertFalse(restored.isDirty(repository.catalog))
        restored.setName("Everyday 2")
        assertTrue(restored.isDirty(repository.catalog))
    }

    @Test
    fun whatCannotBeSavedYetIsStillAChange() {
        val model = create()
        assertFalse(model.isDirty(repository.catalog))
        model.setNotes("Shared")
        assertTrue(model.isDirty(repository.catalog))
        // With a currency, but still without a name.
        model.pickCurrency(CurrencyChoice.Template(EUR))
        assertTrue(model.isDirty(repository.catalog))
    }

    @Test
    fun failedSaveStoresNothingAndCanBeRepeated() {
        val model = create()
        model.fill()
        repository.updateFailure = IllegalStateException()
        model.save()
        assertEquals(R.string.institutions_failed_save, model.error)
        assertTrue(repository.catalog.currencies.isEmpty())
        assertEquals("Everyday", model.form(repository.catalog).name)
        repository.updateFailure = null
        model.save()
        assertEquals(1, accounts.size)
    }

    @Test
    fun violationInOptionalDetailsOpensThem() {
        val model = create()
        model.fill()
        assertFalse(model.detailsExpanded)
        model.setAliases(listOf("*1234", "*1234"))
        model.save()
        assertEquals(Violation.AliasRepeated("*1234"), model.violation)
        assertTrue(model.detailsExpanded)
        model.setAliases(listOf("*1234"))
        assertNull(model.violation)
        model.save()
        assertEquals(listOf("*1234"), accounts.single().aliases)
    }

    @Test
    fun vanishedCurrencyKeepsTheFormOpen() {
        repository.replace(sample())
        val model = create()
        model.setName("Everyday")
        model.pickCurrency(CurrencyChoice.Stored(CurrencyId.random()))
        model.save()
        assertEquals(FormField.CURRENCY, fieldOf(model.violation!!))
        assertNull(model.outcome)
        assertNull(model.error)
        model.pickCurrency(CurrencyChoice.Stored(TOKENS))
        assertNull(model.violation)
        model.save()
        assertEquals(3, accounts.size)
    }

    @Test
    fun newAccountClosesWhenItsInstitutionIsGone() {
        val model = create()
        model.fill()
        repository.replace(FinanceCatalog())
        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun archivedInstitutionIsRefusedOnTheForm() {
        repository.replace(bankOnly.setInstitutionArchived(BANK, true))
        val model = create()
        model.fill()
        model.save()
        assertEquals(Violation.InstitutionArchived, model.violation)
        assertEquals(FormField.FORM, fieldOf(model.violation!!))
    }

    @Test
    fun editingChangesOnlyWhatWasTouched() {
        repository.replace(sample())
        val model = edit()
        assertTrue(model.detailsExpanded)
        assertFalse(model.isDirty(repository.catalog))
        model.setNotes("note")
        assertTrue(model.isDirty(repository.catalog))
        repository.replace(
            repository.catalog
                .editAccount(MAIN, AccountDetails("Renamed", TOKENS, listOf("*1")))
                .setAccountArchived(MAIN, true),
        )
        model.save()
        val account = repository.catalog.accounts.getValue(MAIN)
        assertEquals("Renamed", account.name)
        assertEquals(listOf("*1"), account.aliases)
        assertEquals("note", account.notes)
        assertTrue(account.archived)
    }

    @Test
    fun closesWhenTheAccountIsGone() {
        repository.replace(sample())
        val model = edit()
        repository.replace(FinanceCatalog())
        assertEquals(Outcome.CLOSED, model.outcome)
    }

    @Test
    fun archivesAndRestoresKeepingTheDraft() {
        repository.replace(sample())
        val model = edit()
        model.setName("Typed")
        model.setArchived(true)
        assertTrue(repository.catalog.accounts.getValue(MAIN).archived)
        assertNull(model.outcome)
        assertEquals("Typed", model.form(repository.catalog).name)
        model.setArchived(false)
        assertFalse(repository.catalog.accounts.getValue(MAIN).archived)
    }

    @Test
    fun linkedCardBlocksDeletion() {
        repository.replace(sample())
        val model = edit()
        model.askDelete(true)
        model.delete()
        assertTrue(model.deleteAsked)
        assertEquals(listOf(DEBIT), model.linkedCards(repository.catalog).map { it.id })
        assertNull(model.outcome)
    }

    @Test
    fun deletesAndCloses() {
        repository.replace(sample().deleteCard(DEBIT))
        val model = edit()
        model.delete()
        assertFalse(MAIN in repository.catalog.accounts)
        assertEquals(Outcome.CLOSED, model.outcome)
        model.save()
        assertEquals(1, repository.updates)
    }

    @Test
    fun readOnlyCatalogRefusesEveryChange() {
        repository.stored = FinanceState.Ready(sample(), 1)
        val model = edit()
        model.setName("Other")
        model.save()
        assertEquals(R.string.finance_failed_read_only, model.error)
        model.clearError()
        model.setArchived(true)
        assertEquals(R.string.finance_failed_read_only, model.error)
        assertEquals(sample().accounts.getValue(MAIN), repository.catalog.accounts.getValue(MAIN))
    }
}
