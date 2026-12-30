package skobkin.bankrobber.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import skobkin.bankrobber.capture.event
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.LosslessJson

class UpdatesTest {
    private val app = "com.example.bank"
    private val template = event()
    private var updates = Updates()
    private var made = 0

    private fun post(
        key: String,
        notificationWhen: Long,
        postTime: Long,
        packageName: String = app,
        type: EventType = EventType.POSTED,
        summary: Boolean = false,
    ): CapturedEvent = template.copy(
        id = "event-${++made}",
        type = type,
        packageName = packageName,
        key = key,
        notificationWhen = notificationWhen,
        postTime = postTime,
        isGroupSummary = summary,
    )

    private fun record(event: CapturedEvent): Recorded = updates.record(event).also { updates = it.updates }

    private fun removal(key: String, packageName: String = app) =
        record(post(key, 0, 0, packageName, EventType.REMOVED))

    /** More keys than are kept, none of which has a timestamp that could raise a mark. */
    private fun pushOut() = repeat(Updates.MAX_KEYS) { record(post("filler-${made}", 0, 0)) }

    private fun marked(notificationWhen: Long, postTime: Long) =
        updates.record(post("unknown", notificationWhen, postTime)).marked

    @Test
    fun aPostWithAnEqualTimestampOfEitherKindMayUpdateTheEarlierOne() {
        record(post("k", 100, 200))
        assertEquals(listOf("event-1"), updates.record(post("k", 100, 300)).related)
        assertEquals(listOf("event-1"), updates.record(post("k", 150, 200)).related)
        assertEquals(emptyList<String>(), updates.record(post("k", 150, 300)).related)
        // The same number in the other field is not the same timestamp.
        assertEquals(emptyList<String>(), updates.record(post("k", 200, 100)).related)
    }

    @Test
    fun aZeroIsNoTimestamp() {
        record(post("k", 0, 200))
        assertEquals(emptyList<String>(), record(post("k", 0, 300)).related)
        record(post("l", 100, 0))
        assertEquals(emptyList<String>(), record(post("l", 150, 0)).related)
    }

    @Test
    fun severalUpdatesListAllEarlierPostsOldestFirst() {
        record(post("k", 100, 200))
        record(post("k", 100, 300))
        assertEquals(listOf("event-1", "event-2"), record(post("k", 100, 400)).related)
    }

    @Test
    fun aRemovalClosesItsKey() {
        record(post("k", 100, 200))
        removal("k")
        val again = record(post("k", 100, 200))
        assertEquals(emptyList<String>(), again.related)
        assertFalse(again.marked)
    }

    @Test
    fun twoAppsWithOneKeyStayApart() {
        record(post("k", 100, 200))
        assertEquals(emptyList<String>(), record(post("k", 100, 200, "com.example.wallet")).related)
        removal("k", "com.example.wallet")
        assertEquals(listOf("event-1"), record(post("k", 100, 200)).related)
    }

    @Test
    fun groupSummariesAreNotRecorded() {
        record(post("k", 100, 200, summary = true))
        assertEquals(Updates(), updates)
    }

    @Test
    fun theKeyPostedLongestAgoIsPushedOut() {
        record(post("first", 100, 200))
        record(post("second", 300, 400))
        repeat(Updates.MAX_KEYS - 2) { record(post("filler-$it", 0, 0)) }
        // Posted again, so it is not the oldest any more.
        record(post("first", 100, 500))
        record(post("one more", 0, 0))
        assertEquals(Updates.MAX_KEYS, updates.keys.size)
        assertFalse(updates.keys.any { it.key == "second" })
        assertTrue(updates.keys.any { it.key == "first" })
        assertEquals(Marks(300, 400), updates.marks[app])
    }

    @Test
    fun eitherTimestampAtOrBelowItsMarkAsks() {
        record(post("k", 100, 200))
        pushOut()
        assertTrue(marked(150, 200))
        assertTrue(marked(100, 250))
        assertFalse(marked(150, 250))
    }

    @Test
    fun marksAreKeptByApp() {
        record(post("k", 100, 200))
        pushOut()
        assertFalse(updates.record(post("unknown", 100, 200, "com.example.wallet")).marked)
    }

    @Test
    fun aZeroRaisesNoMarkAndMatchesNone() {
        record(post("k", 0, 200))
        pushOut()
        assertTrue(marked(0, 200))
        assertFalse(marked(0, 250))
        assertTrue(marked(150, 200))

        updates = Updates()
        record(post("k", 100, 0))
        pushOut()
        assertTrue(marked(100, 250))
        assertFalse(marked(0, 250))
    }

    @Test
    fun theTwoMarksRiseIndependently() {
        record(post("k", 100, 400))
        record(post("l", 300, 200))
        pushOut()
        assertTrue(marked(250, 500))
        assertTrue(marked(350, 300))
        assertFalse(marked(350, 500))
    }

    @Test
    fun aKeyThatComesBackStillMatchesWhatWasPushedOut() {
        record(post("k", 100, 200))
        pushOut()
        assertFalse(record(post("k", 300, 400)).marked)
        assertTrue(record(post("k", 100, 500)).marked)
    }

    @Test
    fun postsBeyondSixteenOfAKeyLeaveItsOwnMarks() {
        record(post("k", 100, 200))
        repeat(Updates.MAX_POSTS) { record(post("k", 1_000L + it, 2_000L + it)) }
        assertEquals(Updates.MAX_POSTS, updates.keys.single().posts.size)
        assertEquals(emptyMap<String, Marks>(), updates.marks)
        val again = updates.record(post("k", 100, 3_000))
        assertEquals(emptyList<String>(), again.related)
        assertTrue(again.marked)
        assertTrue(updates.record(post("k", 3_000, 200)).marked)
        assertFalse(updates.record(post("k", 3_000, 3_000)).marked)
        assertFalse(updates.record(post("other", 100, 200)).marked)
    }

    @Test
    fun theOwnMarksOfAKeyArePushedOutWithIt() {
        record(post("k", 100, 200))
        repeat(Updates.MAX_POSTS) { record(post("k", 0, 0)) }
        pushOut()
        assertEquals(Marks(100, 200), updates.marks[app])
    }

    @Test
    fun afterAResetWhatIsNotNewerThanItAsks() {
        updates = Updates.reset(listOf(app), 1_000)
        assertTrue(marked(900, 900))
        assertTrue(marked(1_000, 2_000))
        assertFalse(marked(2_000, 2_000))
        assertFalse(updates.record(post("k", 1, 1, "com.example.wallet")).marked)
    }

    /** What the owner linked is recalled also when the walk recorded it in a span that is gone by then. */
    @Test
    fun aRecallOfAKnownPostAddsNothing() {
        val event = post("k", 100, 200)
        record(event)
        assertEquals(Recorded(updates), updates.recall(event))

        updates = updates.record(post("k", 0, 0, type = EventType.REMOVED), keepClosed = true).updates
        assertEquals(Recorded(updates), updates.recall(event))
    }

    @Test
    fun survivesSerialization() {
        record(post("half \uD83D", 100, 200))
        repeat(Updates.MAX_POSTS) { record(post("k", 1L + it, 0)) }
        pushOut()
        val json = LosslessJson.encode(Updates.serializer(), updates)
        assertEquals(updates, LosslessJson.decode(Updates.serializer(), json))
    }

    @Test
    fun noKeyShowsInText() {
        val recorded = record(post("marker", 100, 200))
        val shown = listOf(updates, recorded, updates.keys.single(), updates.keys.single().posts.single())
        assertFalse(shown.joinToString().contains("marker"))
        assertFalse(shown.joinToString().contains(app))
    }
}
