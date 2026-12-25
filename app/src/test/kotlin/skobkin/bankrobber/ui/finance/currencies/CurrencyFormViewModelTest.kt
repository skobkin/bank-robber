package skobkin.bankrobber.ui.finance.currencies

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.Currency
import skobkin.bankrobber.finance.CurrencyDetails
import skobkin.bankrobber.finance.CurrencyId
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.IsoCurrencies
import skobkin.bankrobber.finance.TextField
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.StorageProblem
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.currencies.CurrencyField.CODE
import skobkin.bankrobber.ui.finance.currencies.CurrencyField.NAME
import skobkin.bankrobber.ui.finance.currencies.CurrencyField.PRECISION
import skobkin.bankrobber.ui.finance.currencies.CurrencyField.SYMBOL

class CurrencyFormViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val euro = CurrencyId.random()
    private val points = CurrencyId.random()
    private val catalog = FinanceCatalog()
        .useTemplate(checkNotNull(IsoCurrencies.find("EUR")), euro)
        .addCustomCurrency(points, CurrencyDetails("PTS", "Points", null, 0))
    private val repository = FakeFinanceRepository(catalog)
    private val saved = SavedStateHandle()

    private fun model(id: CurrencyId? = null, handle: SavedStateHandle = saved) =
        CurrencyFormViewModel(repository, id, handle)

    private fun CurrencyFormViewModel.fill(code: String = "usdt", name: String = "Tether", precision: String = "6") {
        edit(CODE, code)
        edit(NAME, name)
        edit(PRECISION, precision)
    }

    private val added get() = repository.catalog.currencies.values.filter { it.id != euro && it.id != points }

    @Test
    fun createsACurrencyAndHandsItsIdOnOnce() {
        val model = model()
        assertFalse(model.dirty(catalog))
        model.fill()
        model.edit(SYMBOL, "₮")
        assertTrue(model.dirty(repository.catalog))
        model.save()
        // The back handler must not ask to discard what was saved.
        assertFalse(model.dirty(repository.catalog))
        val currency = added.single()
        assertEquals(Currency(currency.id, "USDT", "Tether", "₮", 6), currency)
        assertEquals(currency.id, model.takeSaved())
        assertNull(model.takeSaved())
    }

    @Test
    fun saveAfterSuccessDoesNothing() {
        val model = model()
        model.fill()
        model.save()
        model.takeSaved()
        model.save()
        assertEquals(1, repository.updates)
        assertNull(model.takeSaved())
    }

    @Test
    fun secondSaveWhileOneRunsIsIgnored() {
        val model = model()
        model.fill()
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        model.save()
        model.save()
        gate.complete(Unit)
        assertEquals(1, repository.updates)
        assertEquals(1, added.size)
    }

    @Test
    fun restoredFormMakesNoSecondCurrency() {
        model().apply {
            fill()
            save()
        }
        val restored = model()
        assertEquals("usdt", restored.text(CODE, repository.catalog))
        // Stored in upper case, so there is nothing to discard.
        assertFalse(restored.dirty(repository.catalog))
        restored.save()
        assertEquals(1, added.size)
        assertEquals(added.single().id, restored.takeSaved())
    }

    @Test
    fun draftSurvivesBeforeTheFirstSave() {
        model().fill()
        val restored = model()
        assertEquals("Tether", restored.text(NAME, catalog))
        assertEquals("6", restored.text(PRECISION, catalog))
    }

    @Test
    fun editsKeepTheIsoCodeFixed() {
        val model = model(euro)
        assertTrue(model.codeFixed(catalog))
        assertEquals("EUR", model.text(CODE, catalog))
        assertFalse(model.dirty(catalog))
        model.edit(NAME, "Euro money")
        model.edit(SYMBOL, "€")
        model.edit(PRECISION, "4")
        model.save()
        assertEquals(Currency(euro, "EUR", "Euro money", "€", 4), repository.catalog.currencies[euro])
        assertEquals(euro, model.takeSaved())
    }

    @Test
    fun codeDraftForAnIsoCurrencyIsIgnored() {
        saved[CODE.name] = "XYZ"
        val model = model(euro)
        model.edit(NAME, "Euro money")
        model.save()
        assertEquals("EUR", repository.catalog.currencies.getValue(euro).code)
        assertEquals(euro, model.takeSaved())
    }

    @Test
    fun customCodeCanBeChangedAndUntouchedFieldsStayAsStored() {
        val model = model(points)
        assertFalse(model.codeFixed(catalog))
        model.edit(CODE, "pt2")
        repository.replace(catalog.editCurrency(points, CurrencyDetails("PTS", "Renamed", "p", 0)))
        model.save()
        assertEquals(Currency(points, "PT2", "Renamed", "p", 0), repository.catalog.currencies[points])
    }

    @Test
    fun reservedAndTakenCodesShowAtTheCodeField() {
        val model = model()
        model.fill(code = "gbp")
        model.save()
        assertEquals(Violation.CodeReserved(checkNotNull(IsoCurrencies.find("GBP"))), model.error(CODE))
        assertNull(model.error(NAME))
        model.edit(CODE, " pts ")
        assertNull(model.error(CODE))
        model.save()
        assertEquals(Violation.CodeTaken(points), model.error(CODE))
        assertNull(model.takeSaved())
        assertNull(model.error)
    }

    @Test
    fun violationsShowAtTheirFieldUntilItIsEdited() {
        val model = model()
        model.fill(name = " ")
        model.save()
        assertEquals(Violation.NameBlank, model.error(NAME))
        model.edit(SYMBOL, "x")
        assertEquals(Violation.NameBlank, model.error(NAME))
        model.edit(NAME, "Tether")
        assertNull(model.error(NAME))
        model.edit(SYMBOL, "x".repeat(21))
        model.save()
        assertEquals(Violation.TooLong(TextField.SYMBOL, 20), model.error(SYMBOL))
    }

    @Test
    fun decimalPlacesMustBeANumberInRange() {
        val model = model()
        for (input in listOf("", "two", "-1", "1.5", "+2", "31", "99999999999", "\u0662")) {
            model.fill(precision = input)
            model.save()
            assertEquals(input, Violation.PrecisionInvalid, model.error(PRECISION))
        }
        assertEquals(emptyList<Currency>(), added)
        model.edit(PRECISION, "30")
        assertNull(model.error(PRECISION))
        model.save()
        assertEquals(30, added.single().precision)
    }

    @Test
    fun clearedDecimalPlacesOfAStoredCurrencyAreRefused() {
        val model = model(points)
        model.edit(PRECISION, "")
        model.save()
        assertEquals(Violation.PrecisionInvalid, model.error(PRECISION))
        assertEquals(catalog, repository.catalog)
    }

    @Test
    fun failedSaveKeepsTheTextAndCanBeRepeated() {
        val model = model()
        model.fill()
        repository.updateFailure = IllegalStateException()
        model.save()
        assertEquals(R.string.currency_failed_save, model.error)
        assertNull(model.takeSaved())
        assertEquals("Tether", model.text(NAME, repository.catalog))
        repository.updateFailure = null
        model.save()
        assertEquals(1, added.size)
    }

    @Test
    fun currencyThatDisappearsClosesTheFormOnce() {
        val model = model(points)
        model.edit(NAME, "Other")
        assertFalse(model.takeGone(FinanceState.Ready(catalog)))
        val without = catalog.deleteCurrency(points)
        repository.replace(without)
        model.save()
        assertNull(model.error(NAME))
        assertNull(model.error)
        assertTrue(model.takeGone(FinanceState.Ready(without)))
        assertFalse(model.takeGone(FinanceState.Ready(without)))
    }

    @Test
    fun missingCurrencyOfAReadOnlyCatalogKeepsTheFormOpen() {
        val without = catalog.deleteCurrency(points)
        val model = model(points)
        assertFalse(model.takeGone(FinanceState.Ready(without, unreadable = 1)))
        // Once everything is readable it is known to be gone.
        assertTrue(model.takeGone(FinanceState.Ready(without)))
    }

    @Test
    fun newFormIsNeverGone() {
        assertFalse(model().takeGone(FinanceState.Ready(catalog)))
    }

    @Test
    fun readOnlyCatalogIsNotChanged() {
        repository.stored = FinanceState.Ready(catalog, unreadable = 2)
        val model = model()
        assertFalse(model.canChange(model.state.value as FinanceState.Ready))
        model.fill()
        model.save()
        assertEquals(R.string.finance_failed_read_only, model.error)
        assertNull(model.takeSaved())
    }

    @Test
    fun emptiedFieldIsADraftWithoutTheCatalogToo() {
        repository.stored = FinanceState.Unavailable(StorageProblem.NOT_WRITABLE)
        val model = model(points)
        assertFalse(model.hasDraft())
        model.edit(SYMBOL, "")
        assertTrue(model.hasDraft())
    }
}
