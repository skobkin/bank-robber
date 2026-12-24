package skobkin.bankrobber.ui.finance

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.InstitutionId
import skobkin.bankrobber.finance.Violation
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.NotWritableException
import skobkin.bankrobber.storage.ReadOnlyCatalogException
import skobkin.bankrobber.storage.StorageProblem

class FinanceViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val repository = FakeFinanceRepository()

    private class Model(repository: FakeFinanceRepository) : FinanceViewModel(repository) {
        var violation: Violation? = null
        var done = 0

        fun add(name: String, id: InstitutionId = InstitutionId.random(), onDone: () -> Unit = { done++ }) =
            change(R.string.finance_failed_open, { violation = it }, onDone) {
                it.addInstitution(id, name, null)
            }
    }

    private val names get() = repository.catalog.institutions.values.map { it.name }

    @Test
    fun opensTheStorageOnCreation() {
        assertEquals(FinanceState.Loading, repository.state.value)
        assertEquals(repository.stored, Model(repository).state.value)
    }

    @Test
    fun savedChangeRunsOnDone() {
        val model = Model(repository)
        model.add("Example Bank")
        assertEquals(listOf("Example Bank"), names)
        assertEquals(1, model.done)
        assertNull(model.error)
        assertFalse(model.busy)
    }

    @Test
    fun violationIsHandedOnAndTheNextSaveWorks() {
        val model = Model(repository)
        model.add(" ")
        assertEquals(Violation.NameBlank, model.violation)
        assertEquals(0, model.done)
        assertNull(model.error)
        model.add("Example Bank")
        assertEquals(1, model.done)
    }

    @Test
    fun everythingElseIsIgnoredWhileAChangeRuns() {
        repository.replace(FinanceCatalog().addInstitution(InstitutionId.random(), "Stored", null))
        val model = Model(repository)
        val gate = CompletableDeferred<Unit>()
        repository.gate = gate
        model.add("First")
        assertTrue(model.busy)
        assertFalse(model.canChange(FinanceState.Ready(repository.catalog)))
        model.add("Second")
        model.reset()
        model.retry()
        gate.complete(Unit)
        assertFalse(model.busy)
        assertEquals(listOf("Stored", "First"), names)
        assertEquals(1, repository.updates)
        assertEquals(0, repository.resets)
        assertEquals(0, repository.retries)
    }

    @Test
    fun failureInOnDoneIsNotReportedAsAFailedSave() {
        val model = Model(repository)
        // It reaches the uncaught exception handler, which runTest turns into its own failure.
        assertThrows(IllegalStateException::class.java) {
            runTest { model.add("Example Bank", onDone = { throw IllegalStateException("onDone") }) }
        }
        assertEquals(listOf("Example Bank"), names)
        assertNull(model.error)
        assertFalse(model.busy)
    }

    @Test
    fun eachKindOfFailureHasItsMessage() {
        val model = Model(repository)
        val failures = listOf(
            NotWritableException(RuntimeException()) to R.string.finance_failed_not_writable,
            ReadOnlyCatalogException() to R.string.finance_failed_read_only,
            IllegalStateException() to R.string.finance_failed_open,
        )
        for ((failure, message) in failures) {
            repository.updateFailure = failure
            model.add("Example Bank")
            assertEquals(message, model.error)
            assertFalse(model.busy)
            model.clearError()
        }
        assertEquals(0, model.done)
        assertEquals(emptyList<String>(), names)
    }

    @Test
    fun retryReportsAProblemThatStays() {
        repository.stored = FinanceState.Unavailable(StorageProblem.KEYSTORE_UNAVAILABLE)
        val model = Model(repository)
        model.retry()
        assertEquals(R.string.finance_failed_retry, model.error)
        model.clearError()

        repository.stored = FinanceState.Ready(FinanceCatalog(), 1)
        model.retry()
        assertEquals(R.string.finance_failed_retry, model.error)
        model.clearError()

        repository.stored = FinanceState.Ready(FinanceCatalog())
        model.retry()
        assertNull(model.error)
    }

    @Test
    fun resetErasesAndReportsItsFailure() {
        val model = Model(repository)
        model.add("Example Bank")
        repository.resetFailure = IllegalStateException()
        model.reset()
        assertEquals(R.string.finance_failed_reset, model.error)
        repository.resetFailure = null
        model.clearError()
        model.reset()
        assertEquals(emptyList<String>(), names)
        assertNull(model.error)
    }

    @Test
    fun resetReportsAStorageThatCannotBeSetUpAgain() {
        repository.stored = FinanceState.Unavailable(StorageProblem.DATABASE_UNAVAILABLE)
        repository.afterReset = repository.stored
        val model = Model(repository)
        model.reset()
        assertEquals(1, repository.resets)
        assertEquals(R.string.finance_erased_not_opened, model.error)
        assertFalse(model.busy)
    }
}
