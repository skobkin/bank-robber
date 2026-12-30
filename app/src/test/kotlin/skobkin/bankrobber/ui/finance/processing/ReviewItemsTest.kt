package skobkin.bankrobber.ui.finance.processing

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.DecisionEntry
import skobkin.bankrobber.storage.DecisionLookup

class ReviewItemsTest {
    private fun task(id: String, vararg related: String, reasons: List<String> = emptyList()) = DecisionEntry(
        id,
        DecisionLookup.Found(DecisionState.TASK, 1, Decision(related = related.toList(), reasons = reasons)),
    )

    private fun ids(entries: List<DecisionEntry>) = groupTasks(entries).map { it.eventIds }

    @Test
    fun `unrelated tasks are one item each, the newest first`() {
        assertEquals(listOf(listOf("b"), listOf("a")), ids(listOf(task("b"), task("a"))))
    }

    @Test
    fun `a chain of updates is one item with the newest event first`() {
        val chain = listOf(task("c", "b"), task("x"), task("b", "a"), task("a"))

        assertEquals(listOf(listOf("c", "b", "a"), listOf("x")), ids(chain))
    }

    @Test
    fun `updates of one post that is decided already are one item`() {
        assertEquals(listOf(listOf("c", "b")), ids(listOf(task("c", "a"), task("b", "a"))))
    }

    @Test
    fun `a row that cannot be read is an item of its own and says so`() {
        val items = groupTasks(listOf(DecisionEntry("b", DecisionLookup.Unreadable), task("a")))

        assertEquals(listOf(listOf("b"), listOf("a")), items.map { it.eventIds })
        assertEquals(listOf(true, false), items.map { it.unreadable })
    }

    @Test
    fun `the reasons of an item are those of all its rows, each once`() {
        val items = groupTasks(
            listOf(
                task("b", "a", reasons = listOf(Decision.POSSIBLE_UPDATE, "ISSUE")),
                task("a", reasons = listOf("ISSUE")),
            ),
        )

        assertEquals(listOf(Decision.POSSIBLE_UPDATE, "ISSUE"), items.single().reasons)
    }

    @Test
    fun `every page of the tasks is read before they are grouped`() = runTest {
        val processing = FakeProcessingRepository()
        processing.pageSize = 1
        processing.put("a", DecisionState.TASK)
        processing.put("b", DecisionState.TASK, Decision(related = listOf("a")))
        processing.put("c", DecisionState.UNCERTAIN)
        processing.put("d", DecisionState.UNMATCHED)
        processing.put("e", DecisionState.PROBLEM)

        val items = reviewItems(processing)

        assertEquals(listOf(listOf("b", "a")), items.map { it.eventIds })
    }

    @Test
    fun `an item acts on every alert that still waits and on no other`() {
        fun alert(id: String, state: DecisionState?, vararg reasons: String) = AlertView(
            id,
            state?.let { DecisionLookup.Found(it, 1, Decision(reasons = reasons.toList())) } ?: DecisionLookup.Unreadable,
            EventLookup.Missing,
            emptyList(),
        )
        val alerts = listOf(
            alert("task", DecisionState.TASK),
            alert("waiting", DecisionState.WAITING),
            alert("problem", DecisionState.PROBLEM),
            alert("placeholder", DecisionState.PROBLEM, Decision.UNREADABLE_EVENT),
            alert("done", DecisionState.DONE),
            alert("unreadable", null),
        )

        assertEquals(setOf("task", "waiting", "problem"), openAlerts("task", DecisionState.TASK, alerts))
    }
}
