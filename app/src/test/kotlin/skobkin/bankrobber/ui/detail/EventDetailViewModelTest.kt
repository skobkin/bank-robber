package skobkin.bankrobber.ui.detail

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.transactions.FakeEventLookups
import skobkin.bankrobber.ui.finance.transactions.FakeTransactionRepository

class EventDetailViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val finance = FakeFinanceRepository()
    private val transactions = FakeTransactionRepository()
    private val events = FakeEventLookups()

    private fun model(eventId: String = "shown") =
        EventDetailViewModel(eventId, events, finance, transactions, SavedStateHandle())

    @Test
    fun theFinanceStorageIsOpenedForTheCount() {
        transactions.eventLinks["shown"] = 2
        transactions.eventLinks["other"] = 7

        val model = model()

        assertTrue(finance.state.value is FinanceState.Ready)
        assertEquals(2, model.linkedTransactions)
    }

    @Test
    fun theCountIsUnknownUntilItArrivesAndFollowsChanges() {
        transactions.eventLinks["shown"] = 1
        val gate = CompletableDeferred<Unit>().also { transactions.countGate = it }
        val model = model()
        assertNull(model.linkedTransactions)

        gate.complete(Unit)
        assertEquals(1, model.linkedTransactions)

        transactions.eventLinks["shown"] = 0
        transactions.changed()
        assertEquals(0, model.linkedTransactions)
    }

    @Test
    fun aCountThatTakesTooLongStaysUnknown() = runTest {
        transactions.eventLinks["shown"] = 1
        val gate = CompletableDeferred<Unit>().also { transactions.countGate = it }
        val model = model()

        advanceTimeBy(1_500)
        gate.complete(Unit)

        assertNull(model.linkedTransactions)
    }

    @Test
    fun deletingDoesNotWaitForACountThatNeverComes() {
        transactions.countGate = CompletableDeferred()
        val model = model()

        model.delete()

        assertEquals(listOf("shown"), events.deleted)
        assertTrue(model.deleted)
        assertNull(model.linkedTransactions)
    }
}
