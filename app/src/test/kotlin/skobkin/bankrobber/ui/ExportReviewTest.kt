package skobkin.bankrobber.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.ui.export.ExportReview
import skobkin.bankrobber.ui.export.ExportScope
import skobkin.bankrobber.ui.export.maxSeq

class ExportReviewTest {
    private val events = listOf(
        stored(3, "com.example.b", EventType.REMOVED),
        stored(2, "com.example.b"),
        stored(1, "com.example.a"),
    )
    private val all = ExportReview(ExportScope.ALL, emptySet(), EventFilter(), cutoffSeq = 3, excludedIds = emptySet())

    private fun ids(review: ExportReview) = review.included(events).map { it.seq }

    @Test
    fun scopes() {
        assertEquals(listOf(3L, 2L, 1L), ids(all))
        assertEquals(listOf(1L), ids(all.copy(scope = ExportScope.APPS, apps = setOf("com.example.a"))))
        assertEquals(emptyList<Long>(), ids(all.copy(scope = ExportScope.APPS)))
        val filter = EventFilter(setOf("com.example.b"), EventType.POSTED)
        assertEquals(listOf(2L), ids(all.copy(scope = ExportScope.FILTER, historyFilter = filter)))
    }

    @Test
    fun exclusionsStayInReviewList() {
        val review = all.copy(excludedIds = setOf("id2"))
        assertEquals(listOf(3L, 1L), ids(review))
        assertEquals(3, review.candidates(events).size)
    }

    @Test
    fun laterEventsAreNotIncluded() {
        val review = all.copy(cutoffSeq = 2)
        assertEquals(listOf(2L, 1L), ids(review))
        assertEquals(1, review.arrivedAfter(events))
        assertEquals(3L, maxSeq(events))
        assertEquals(0L, maxSeq(emptyList()))
    }
}
