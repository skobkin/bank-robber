package skobkin.bankrobber.ui.finance.processing

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.R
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

    @Test
    fun `what another screen changed is read again`() {
        uncertain(1)
        val model = model()

        uncertain(2)
        changes.value++

        assertEquals(2, model.rows!!.size)
    }

    @Test
    fun `a list that cannot be read is said to have failed until it is read`() {
        uncertain(1)
        processing.pageFailure = IllegalStateException()
        val model = model()
        assertEquals(true, model.failed)

        processing.pageFailure = null
        model.refresh()

        assertEquals(false, model.failed)
        assertEquals(1, model.rows!!.size)
    }

    @Test
    fun `a deleted notification is told from one that cannot be read`() {
        uncertain(2)
        events.lookups.remove("event-1")
        events.lookups["event-2"] = EventLookup.Unreadable

        val rows = model().rows!!

        assertEquals(listOf(EventLookup.Unreadable, EventLookup.Missing), rows.map { it.event })
        assertEquals(
            listOf(R.string.review_item_event_unreadable, R.string.review_item_event_deleted),
            rows.map { eventProblemText(it.event) },
        )
    }
}
