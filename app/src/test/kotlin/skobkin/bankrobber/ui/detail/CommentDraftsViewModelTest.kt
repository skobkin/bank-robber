package skobkin.bankrobber.ui.detail

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import skobkin.bankrobber.capture.FakeEvents
import skobkin.bankrobber.storage.EventRepository
import skobkin.bankrobber.ui.finance.MainDispatcherRule

class CommentDraftsViewModelTest {
    @get:Rule
    val dispatcher = MainDispatcherRule()

    private class Comments : EventRepository by FakeEvents() {
        val written = mutableListOf<Pair<String, String?>>()
        var gate: CompletableDeferred<Unit>? = null
        var failure: Exception? = null

        override suspend fun setComment(eventId: String, comment: String?) {
            gate?.await()
            failure?.let { throw it }
            written += eventId to comment
        }
    }

    private val events = Comments()
    private val saved = SavedStateHandle()
    private val drafts = CommentDraftsViewModel(events, saved)

    @Test
    fun oneDraftPerNotification() {
        assertNull(drafts.text("a"))

        drafts.edit("a", "first")
        drafts.edit("b", "other")
        drafts.edit("a", "second")

        assertEquals("second", drafts.text("a"))
        assertEquals("other", drafts.text("b"))
        assertTrue(drafts.isUnsaved("a"))
        assertFalse(drafts.isUnsaved("c"))
    }

    @Test
    fun savingWritesTheDraftAndKeepsItForTheScreenToClear() {
        drafts.edit("a", "text")

        drafts.save("a")

        assertEquals(listOf<Pair<String, String?>>("a" to "text"), events.written)
        assertEquals("text", drafts.text("a"))
        // Written, so nothing would be lost, even before a screen has seen it in storage.
        assertFalse(drafts.isUnsaved("a"))
        assertFalse(drafts.isSaving("a"))
    }

    @Test
    fun anEmptyDraftRemovesTheComment() {
        drafts.edit("a", "")

        drafts.save("a")

        assertEquals(listOf<Pair<String, String?>>("a" to null), events.written)
    }

    @Test
    fun aFailedSaveKeepsTheTextAndIsToldUntilTheNextSave() {
        drafts.edit("a", "text")
        events.failure = IllegalStateException()

        drafts.save("a")

        assertEquals("text", drafts.text("a"))
        assertTrue(drafts.isUnsaved("a"))
        assertTrue(drafts.failed("a"))
        assertFalse(drafts.failed("b"))
        assertFalse(drafts.isSaving("a"))

        events.failure = null
        drafts.save("a")

        assertFalse(drafts.failed("a"))
    }

    @Test
    fun aToldFailureIsNotToldAgain() {
        drafts.edit("a", "text")
        events.failure = IllegalStateException()
        drafts.save("a")

        drafts.clearFailure("a")

        assertFalse(drafts.failed("a"))
    }

    @Test
    fun whatIsTypedDuringASaveStaysUnsaved() {
        val gate = CompletableDeferred<Unit>().also { events.gate = it }
        drafts.edit("a", "sent")
        drafts.save("a")
        assertTrue(drafts.isSaving("a"))
        assertFalse(drafts.isSaving("b"))

        drafts.edit("a", "typed since")
        gate.complete(Unit)

        assertEquals(listOf<Pair<String, String?>>("a" to "sent"), events.written)
        assertEquals("typed since", drafts.text("a"))
        assertTrue(drafts.isUnsaved("a"))
    }

    @Test
    fun aSecondSaveWhileOneRunsIsIgnored() {
        val gate = CompletableDeferred<Unit>().also { events.gate = it }
        drafts.edit("a", "one")
        drafts.save("a")
        drafts.edit("a", "two")

        drafts.save("a")
        gate.complete(Unit)

        assertEquals(listOf<Pair<String, String?>>("a" to "one"), events.written)
    }

    @Test
    fun draftsAreRestoredFromSavedState() {
        drafts.edit("a", "first")
        drafts.edit("b", "second")

        val restored = CommentDraftsViewModel(events, saved)

        assertEquals("first", restored.text("a"))
        assertEquals("second", restored.text("b"))
        assertTrue(restored.isUnsaved("a"))
    }

    @Test
    fun aDroppedDraftLeavesNoSavedState() {
        drafts.edit("a", "first")
        drafts.edit("b", "second")
        assertEquals(2, saved.keys().size)

        drafts.edit("a", null)

        assertNull(drafts.text("a"))
        assertEquals(1, saved.keys().size)
    }
}
