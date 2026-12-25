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
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

class InstitutionFormViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val repository = FakeFinanceRepository()
    private val saved = SavedStateHandle()

    private fun model(existing: InstitutionId? = null, handle: SavedStateHandle = saved) =
        InstitutionFormViewModel(repository, handle, existing)

    private val institutions get() = repository.catalog.institutions.values.toList()

    @Test
    fun createsWithNameAlone() {
        val model = model()
        model.setName(" Example Bank ")
        model.save()
        assertEquals(listOf("Example Bank"), institutions.map { it.name })
        assertEquals(model.id, institutions.single().id)
        assertNull(institutions.single().notes)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun secondSaveDuringOrAfterTheFirstChangesNothing() {
        val model = model()
        model.setName("Example Bank")
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        model.save()
        model.save()
        gate.complete(Unit)
        model.save()
        assertEquals(1, repository.updates)
        assertEquals(1, institutions.size)
        assertEquals(Outcome.SAVED, model.outcome)
    }

    @Test
    fun saveRepeatedAfterRestoreFinishesWithoutASecondOne() {
        val first = model()
        first.setName("Example Bank")
        first.save()
        val restored = model(handle = saved.restored())
        assertEquals(first.id, restored.id)
        restored.setName("Example Bank Two")
        restored.save()
        assertEquals(listOf("Example Bank Two"), institutions.map { it.name })
        assertEquals(Outcome.SAVED, restored.outcome)
    }

    @Test
    fun formRestoredAfterItsSaveHasNothingToDiscard() {
        val first = model()
        // Stored without the space.
        first.setName("Example Bank ")
        first.save()
        val restored = model(handle = saved.restored())
        assertEquals("Example Bank ", restored.form(repository.catalog).name)
        assertFalse(restored.isDirty(repository.catalog))
        restored.setName("")
        assertTrue(restored.isDirty(repository.catalog))
    }

    @Test
    fun draftSurvivesRestore() {
        model().apply {
            setName("Example Bank")
            setNotes("note")
        }
        val restored = model(handle = saved.restored())
        assertEquals(InstitutionForm("Example Bank", "note"), restored.form(FinanceCatalog()))
        assertTrue(restored.isDirty(FinanceCatalog()))
    }

    @Test
    fun violationIsAtItsFieldUntilThatFieldIsEdited() {
        val model = model()
        model.save()
        assertEquals(Violation.NameBlank, model.violation)
        assertEquals(FormField.NAME, fieldOf(model.violation!!))
        assertNull(model.outcome)
        model.setNotes("x")
        assertEquals(Violation.NameBlank, model.violation)
        model.setName("E")
        assertNull(model.violation)
    }

    @Test
    fun failedSaveKeepsTheTextAndCanBeRepeated() {
        val model = model()
        model.setName("Example Bank")
        repository.updateFailure = IllegalStateException()
        model.save()
        assertEquals(R.string.institutions_failed_save, model.error)
        assertEquals("Example Bank", model.form(repository.catalog).name)
        assertNull(model.outcome)
        repository.updateFailure = null
        model.save()
        assertEquals(1, institutions.size)
    }

    @Test
    fun editingKeepsWhatWasChangedElsewhere() {
        repository.replace(sample())
        val model = model(existing = BANK)
        assertFalse(model.isDirty(repository.catalog))
        model.setNotes("New notes")
        repository.replace(
            repository.catalog
                .editInstitution(BANK, "Renamed", "Main bank")
                .linkPackage(BANK, "com.example.bank")
                .setInstitutionArchived(BANK, true),
        )
        model.save()
        val bank = institutions.single()
        assertEquals("Renamed", bank.name)
        assertEquals("New notes", bank.notes)
        assertEquals(setOf("com.example.bank"), bank.packages)
        assertTrue(bank.archived)
    }

    @Test
    fun closesWhenTheEditedInstitutionIsGone() {
        repository.replace(FinanceCatalog().addInstitution(BANK, "Example Bank", null))
        val model = model(existing = BANK)
        model.setName("Other")
        repository.replace(FinanceCatalog())
        assertEquals(Outcome.CLOSED, model.outcome)
        model.save()
        assertEquals(0, repository.updates)
    }

    @Test
    fun readOnlyCatalogIsNotChanged() {
        repository.stored = FinanceState.Ready(FinanceCatalog(), 1)
        val model = model()
        model.setName("Example Bank")
        model.save()
        assertEquals(R.string.finance_failed_read_only, model.error)
        assertNull(model.outcome)
    }
}
