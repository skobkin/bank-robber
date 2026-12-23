package skobkin.bankrobber.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.ui.export.ExportReview
import skobkin.bankrobber.ui.export.ExportScope
import skobkin.bankrobber.ui.export.ListedRecords

class ExportReviewTest {
    private val events = listOf(
        stored(3, "com.example.b", EventType.REMOVED),
        stored(2, "com.example.b"),
        stored(1, "com.example.a"),
    )
    private val all =
        ExportReview(ExportScope.ALL, emptySet(), EventFilter(), ListedRecords.of(events), excludedIds = emptySet())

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
    fun eventsNotListedAreAnnouncedButNotIncluded() {
        val review = all.copy(listed = ListedRecords.of(events.filter { it.seq == 2L }))
        assertEquals(listOf(2L), ids(review))
        assertEquals(2, review.notListed(events))
        assertEquals(1, review.copy(scope = ExportScope.APPS, apps = setOf("com.example.b")).notListed(events))
    }

    @Test
    fun listedRecordsSurviveSavingWithTheirGaps() {
        val listed = ListedRecords.of(listOf(stored(7), stored(5), stored(4)))
        val restored = ListedRecords.of(listed.toLongArray())
        assertEquals(listed, restored)
        assertEquals(listOf(4L, 5L, 7L), (1L..9L).filter { stored(it) in restored })
        val none = ListedRecords.of(ListedRecords.of(emptyList()).toLongArray())
        assertEquals(emptyList<Long>(), (0L..9L).filter { stored(it) in none })
    }
}
