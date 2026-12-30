package skobkin.bankrobber.ui.finance.processing

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.finance.rules.Bank
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.ui.finance.FakeFinanceRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule
import skobkin.bankrobber.ui.finance.transactions.FakeEventLookups

class UncertainViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private val processing = FakeProcessingRepository()
    private val events = FakeEventLookups()
    private val changes = MutableStateFlow(0L)

    private fun uncertain(count: Int) = (1..count).map { number ->
        val id = "event-$number"
        processing.put(id, DecisionState.UNCERTAIN)
        events.lookups[id] = EventLookup.Found(StoredEvent(number.toLong(), Bank.event("Text $number", id = id), null))
        id
    }

    private fun model() = UncertainViewModel(FakeFinanceRepository(), processing, events, changes)

    @Test
    fun `it lists the uncertain ones newest first and shows more on request`() {
        uncertain(UNCERTAIN_PAGE + 2)
        processing.put("task", DecisionState.TASK)

        val model = model()

        assertEquals(UNCERTAIN_PAGE, model.rows!!.size)
        assertEquals("event-${UNCERTAIN_PAGE + 2}", model.rows!!.first().eventId)
        assertEquals(true, model.more)
        model.showMore()
        assertEquals(UNCERTAIN_PAGE + 2, model.rows!!.size)
        assertEquals(false, model.more)
    }

    @Test
    fun `a change is read again and leaving all empties the list`() {
        uncertain(2)
        val model = model()

        model.leaveAll()
        changes.value++

        assertEquals(listOf("leave all"), processing.calls)
        assertEquals(0, model.rows!!.size)
    }
}
