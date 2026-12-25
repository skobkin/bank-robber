package skobkin.bankrobber.ui.finance.institutions

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

class InstitutionListsTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val first = InstitutionId("00000000-0000-0000-0000-000000000001")
    private val second = InstitutionId("00000000-0000-0000-0000-000000000002")
    private val catalog = FinanceCatalog()
        .addInstitution(second, "beta", null)
        .addInstitution(first, "Beta", null)
        .addInstitution(InstitutionId.random(), "alpha", "Salary goes here")

    private fun names(query: String = "", archived: Boolean = false, of: FinanceCatalog = catalog) =
        institutionRows(of, query, archived).map { it.institution.name }

    @Test
    fun sortsByNameIgnoringCaseThenById() {
        assertEquals(listOf("alpha", "Beta", "beta"), names())
    }

    @Test
    fun sortsLettersWithMarksNextToTheirBaseLetters() {
        val marked = FinanceCatalog()
            .addInstitution(first, "Zuno", null)
            .addInstitution(second, "\u010cesk\u00e1", null)
        assertEquals(listOf("\u010cesk\u00e1", "Zuno"), names(of = marked))
    }

    @Test
    fun searchesNamesAndNotesIgnoringCase() {
        assertEquals(listOf("Beta", "beta"), names(" BET "))
        assertEquals(listOf("alpha"), names("salary"))
        assertEquals(emptyList<String>(), names("gamma"))
    }

    @Test
    fun filtersByArchived() {
        val archived = catalog.setInstitutionArchived(first, true)
        assertEquals(listOf("alpha", "beta"), names(of = archived))
        assertEquals(listOf("Beta"), names(archived = true, of = archived))
    }

    @Test
    fun countsChildrenThatAreNotArchived() {
        val row = institutionRows(sample().setAccountArchived(SAVINGS, true), "", false).single()
        assertEquals(1, row.accounts)
        assertEquals(1, row.cards)
    }

    @Test
    fun archivedChildrenAreShownOnlyOnRequest() {
        val archived = sample().setAccountArchived(MAIN, true).setCardArchived(DEBIT, true)
        assertEquals(listOf(SAVINGS), accountsShown(archived, BANK, false).map { it.id })
        assertEquals(listOf(MAIN, SAVINGS), accountsShown(archived, BANK, true).map { it.id })
        assertTrue(cardsShown(archived, BANK, false).isEmpty())
        assertEquals(1, cardsShown(archived, BANK, true).size)
    }

    @Test
    fun cardOffersArchivedAccountsOnlyWhenLinkedOrSelected() {
        val archived = sample().setAccountArchived(MAIN, true).setAccountArchived(SAVINGS, true)
        assertTrue(accountsOffered(archived, BANK, emptySet(), emptySet()).isEmpty())
        assertEquals(listOf(MAIN), accountsOffered(archived, BANK, setOf(MAIN), emptySet()).map { it.id })
        assertEquals(listOf(SAVINGS), accountsOffered(archived, BANK, emptySet(), setOf(SAVINGS)).map { it.id })
    }

    @Test
    fun lastFourTakesAtMostFourAsciiDigits() {
        for (input in listOf("", "0", "0042")) assertTrue(input, isLastFourInput(input))
        for (input in listOf("00421", "4111111111111111", "4111 1111 1111 1111", "12a", " 12", "\u0661", "-1")) {
            assertFalse(input, isLastFourInput(input))
        }
    }

    @Test
    fun aPastedTextIsSearchedForAsItIsShown() {
        val model = InstitutionListViewModel(FakeFinanceRepository(catalog), SavedStateHandle())
        model.search("alpha\nIBAN")
        assertEquals("alpha IBAN", model.query)
        model.search("\nalpha\n")
        assertEquals("alpha", model.query)
    }

    @Test
    fun listKeepsSearchAndFilter() {
        val saved = SavedStateHandle()
        val model = InstitutionListViewModel(FakeFinanceRepository(catalog), saved)
        model.search("alp")
        model.showArchived(true)
        val restored = InstitutionListViewModel(FakeFinanceRepository(catalog), saved.restored())
        assertEquals("alp", restored.query)
        assertTrue(restored.showArchived)
        assertTrue(restored.rows(catalog).isEmpty())
        restored.showArchived(false)
        assertEquals(listOf("alpha"), restored.rows(catalog).map { it.institution.name })
    }

    @Test
    fun clearingTheFilterShowsAllActiveInstitutions() {
        val model = InstitutionListViewModel(FakeFinanceRepository(catalog), SavedStateHandle())
        val all = model.rows(catalog)
        assertTrue(all.size > 1)
        model.search("alp")
        model.showArchived(true)
        model.clearFilter()
        assertEquals(all, model.rows(catalog))
    }
}
