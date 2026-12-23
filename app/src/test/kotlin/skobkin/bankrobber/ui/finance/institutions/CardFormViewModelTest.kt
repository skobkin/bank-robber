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
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

class CardFormViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val repository = FakeFinanceRepository(sample())
    private val saved = SavedStateHandle()

    private fun create(handle: SavedStateHandle = saved) =
        CardFormViewModel(repository, handle, CardTarget.New(BANK))

    private fun edit() = CardFormViewModel(repository, saved, CardTarget.Existing(DEBIT))

    private fun card(model: CardFormViewModel) = repository.catalog.cards.getValue(model.id)

    @Test
    fun createsWithNameAlone() {
        val model = create()
        model.setName("Virtual")
        model.save()
        assertNull(card(model).lastFour)
        assertTrue(card(model).accountIds.isEmpty())
        assertEquals(Outcome.SAVED, model.takeOutcome())
    }

    @Test
    fun longerInputForTheDigitsIsRefusedAndNotKept() {
        val model = create()
        model.setLastFour("12")
        for (input in listOf("4111111111111111", "4111 1111 1111 1111", "12345")) {
            model.setLastFour(input)
            assertTrue(model.lastFourRefused)
            assertEquals("12", model.form(repository.catalog).lastFour)
        }
        assertFalse(saved.keys().any { saved.get<Any>(it).toString().contains("4111") })
        model.setLastFour("0042")
        assertFalse(model.lastFourRefused)
        assertEquals("0042", model.form(repository.catalog).lastFour)
    }

    @Test
    fun tooFewDigitsAreRefusedAtTheirField() {
        val model = create()
        model.setName("Virtual")
        model.setLastFour("42")
        model.save()
        assertEquals(Violation.LastFourInvalid, model.violation)
        assertEquals(FormField.LAST_FOUR, fieldOf(model.violation!!))
        model.setLastFour("")
        assertNull(model.violation)
        model.save()
        assertNull(card(model).lastFour)
    }

    @Test
    fun secondSaveAndRestoreMakeOneCard() {
        val model = create()
        model.setName("Virtual")
        model.setLinked(SAVINGS, true)
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        model.save()
        model.save()
        gate.complete(Unit)
        model.save()
        assertEquals(1, repository.updates)
        val restored = create(saved.restored())
        assertEquals(model.id, restored.id)
        assertEquals(setOf(SAVINGS), restored.form(repository.catalog).accountIds)
        restored.save()
        assertEquals(2, repository.catalog.cards.size)
    }

    @Test
    fun failedSaveCanBeRepeated() {
        val model = create()
        model.setName("Virtual")
        repository.updateFailure = IllegalStateException()
        model.save()
        assertEquals(R.string.institutions_failed_save, model.error)
        repository.updateFailure = null
        model.save()
        assertEquals("Virtual", card(model).name)
    }

    @Test
    fun vanishedAccountIsShownAtTheListAndDropped() {
        val model = create()
        model.setName("Virtual")
        model.setLinked(MAIN, true)
        model.setLinked(SAVINGS, true)
        repository.replace(repository.catalog.deleteAccount(SAVINGS))
        model.save()
        assertEquals(FormField.ACCOUNTS, fieldOf(model.violation!!))
        assertNull(model.outcome)
        assertEquals(setOf(MAIN), model.form(repository.catalog).accountIds)
        model.save()
        assertEquals(setOf(MAIN), card(model).accountIds)
    }

    @Test
    fun accountArchivedInTheMeantimeStaysUncheckable() {
        val model = create()
        model.setName("Virtual")
        model.setLinked(SAVINGS, true)
        repository.replace(repository.catalog.setAccountArchived(SAVINGS, true))
        model.save()
        assertEquals(Violation.AccountArchived(SAVINGS), model.violation)
        assertTrue(model.offeredAccounts(repository.catalog).any { it.id == SAVINGS })
        model.setLinked(SAVINGS, false)
        assertNull(model.violation)
        model.save()
        assertTrue(card(model).accountIds.isEmpty())
    }

    @Test
    fun editingKeepsUntouchedDetailsAndArchivedLinks() {
        val model = edit()
        assertFalse(model.isDirty(repository.catalog))
        model.setName("Renamed")
        repository.replace(repository.catalog.setAccountArchived(MAIN, true).setCardArchived(DEBIT, true))
        model.save()
        val card = repository.catalog.cards.getValue(DEBIT)
        assertEquals("Renamed", card.name)
        assertEquals("0042", card.lastFour)
        assertEquals(setOf(MAIN), card.accountIds)
        assertTrue(card.archived)
    }

    @Test
    fun archivesRestoresAndDeletes() {
        val model = edit()
        model.setArchived(true)
        assertTrue(card(model).archived)
        model.setArchived(false)
        assertFalse(card(model).archived)
        model.askDelete(true)
        model.delete()
        assertFalse(DEBIT in repository.catalog.cards)
        assertEquals(2, repository.catalog.accounts.size)
        assertEquals(Outcome.CLOSED, model.takeOutcome())
    }

    @Test
    fun closesWhenTheCardOrItsInstitutionIsGone() {
        val existing = edit()
        val new = create(SavedStateHandle())
        repository.replace(FinanceCatalog())
        assertEquals(Outcome.CLOSED, existing.takeOutcome())
        assertEquals(Outcome.CLOSED, new.takeOutcome())
    }
}
