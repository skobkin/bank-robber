package skobkin.bankrobber.ui.finance.institutions

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

class InstitutionDetailViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val repository = FakeFinanceRepository(sample())
    private val saved = SavedStateHandle()

    private fun model(handle: SavedStateHandle = saved) =
        InstitutionDetailViewModel(repository, FakeSettingsRepository(), handle, BANK)

    private val bank get() = repository.catalog.institutions.getValue(BANK)

    @Test
    fun archivesAndRestoresAfterTheQuestion() {
        val model = model()
        model.askArchive(true)
        model.setArchived(true)
        assertFalse(model.archiveAsked)
        assertTrue(bank.archived)
        assertFalse(repository.catalog.accounts.getValue(MAIN).archived)
        model.setArchived(false)
        assertFalse(bank.archived)
    }

    @Test
    fun refusedDeletionShowsTheBlockers() {
        val model = model()
        model.askDelete(true)
        model.delete()
        assertTrue(model.deleteAsked)
        assertTrue(model.hasDependents(repository.catalog))
        assertNull(model.outcome)
        assertNull(model.error)
    }

    @Test
    fun deletesAnEmptyInstitutionAndCloses() {
        repository.replace(FinanceCatalog().addInstitution(BANK, "Example Bank", null))
        val model = model()
        model.delete()
        assertTrue(repository.catalog.institutions.isEmpty())
        assertEquals(Outcome.CLOSED, model.takeOutcome())
        model.delete()
        assertNull(model.takeOutcome())
        assertEquals(1, repository.updates)
    }

    @Test
    fun failedChangeHasItsMessage() {
        val model = model()
        repository.updateFailure = IllegalStateException()
        model.setArchived(true)
        assertEquals(R.string.institutions_failed_archive, model.error)
    }

    @Test
    fun closesWhenTheInstitutionIsGone() {
        val model = model()
        assertNull(model.outcome)
        repository.replace(FinanceCatalog())
        assertEquals(Outcome.CLOSED, model.takeOutcome())
    }

    @Test
    fun keepsTheSwitchAndOpenDialogs() {
        model().apply {
            showArchived(true)
            askDelete(true)
        }
        val restored = model(saved.restored())
        assertTrue(restored.showArchived)
        assertTrue(restored.deleteAsked)
        assertFalse(restored.archiveAsked)
    }
}
