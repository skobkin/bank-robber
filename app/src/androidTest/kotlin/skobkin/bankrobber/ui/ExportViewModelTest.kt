package skobkin.bankrobber.ui

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import skobkin.bankrobber.export.JsonlExporter
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventFilter
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.ui.export.ExportResult
import skobkin.bankrobber.ui.export.ExportScope
import skobkin.bankrobber.ui.export.ExportViewModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/** Drives the view model directly and writes to files in the app cache. */
@RunWith(AndroidJUnit4::class)
class ExportViewModelTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val file = File(context.cacheDir, "test-export-${UUID.randomUUID()}.jsonl")

    // Newest first, as storage delivers them.
    private val reviewed = listOf(stored(3), stored(2), stored(1))
    private val later = listOf(stored(4)) + reviewed

    private val complete = HistorySnapshot(reviewed, loading = false)
    private val stopped = HistorySnapshot(reviewed.take(1), loading = true, stopped = true)

    @After
    fun deleteFile() {
        file.delete()
    }

    @Test
    fun confirmedRecordsAreWrittenWithoutLaterArrivals() {
        val model = model()
        onMain {
            model.beginReview(complete)
            model.include("id2", false)
        }
        confirm(model, HistorySnapshot(later, loading = false))
        export(model, HistorySnapshot(later, loading = false))

        assertEquals(ExportResult.Done(2), await(model))
        assertFileHolds(stored(1), stored(3))
    }

    @Test
    fun restoredStateReproducesTheReviewedSet() {
        val saved = SavedStateHandle()
        val first = model(saved)
        onMain {
            first.beginReview(complete)
            first.include("id1", false)
        }
        confirm(first, complete)
        // A new process: only saved state is left, the confirmed list is gone.
        val restored = model(copy(saved))
        export(restored, HistorySnapshot(later, loading = false))

        assertEquals(ExportResult.Done(2), await(restored))
        assertFileHolds(stored(2), stored(3))
    }

    @Test
    fun selectedAppsScopeWritesOnlyThoseApps() {
        val model = model()
        onMain {
            model.chooseScope(ExportScope.APPS)
            model.chooseApp("com.example.b", true)
            model.beginReview(complete)
        }
        confirm(model, complete)
        export(model, complete)

        assertEquals(ExportResult.Done(1), await(model))
        assertFileHolds(stored(2))
    }

    @Test
    fun filterScopeAppliesTheHistoryFilter() {
        val filter = EventFilter(type = EventType.REMOVED)
        val model = model()
        onMain {
            model.chooseScope(ExportScope.FILTER)
            model.beginReview(complete)
            model.freeze(complete, filter)
            model.confirm()
        }
        export(model, complete)

        assertEquals(ExportResult.Done(1), await(model))
        assertFileHolds(stored(1))
    }

    @Test
    fun selectedAppsWithNothingChosenExportNothing() {
        val model = model()
        onMain {
            model.chooseScope(ExportScope.APPS)
            model.beginReview(complete)
            model.freeze(complete, EventFilter())
            assertNull(model.pending)
            assertFalse(model.confirm())
        }
        export(model, complete)

        assertEquals(ExportResult.ReviewLost, await(model))
        assertFalse(file.exists())
    }

    @Test
    fun nothingIsFrozenWithoutAReviewOrDuringARunningLoad() {
        val model = model()
        onMain {
            model.freeze(complete, EventFilter())
            assertNull(model.pending)
            model.beginReview(complete)
            model.freeze(HistorySnapshot(reviewed.take(1), loading = true), EventFilter())
            assertNull(model.pending)
            // The load finishes: now the whole list can be taken.
            model.freeze(complete, EventFilter())
            assertEquals(3, model.pending?.records?.size)
        }
    }

    @Test
    fun stoppedLoadRestartingWhileTheDialogIsOpenAddsNothing() {
        val history = MutableStateFlow(stopped)
        val model = model()
        onMain {
            model.beginReview(history.value)
            model.freeze(history.value, EventFilter())
        }
        history.value = HistorySnapshot()
        history.value = complete
        onMain { model.confirm() }
        export(model, history)

        assertEquals(ExportResult.Done(1, incomplete = true), await(model))
        assertFileHolds(stored(3))
    }

    @Test
    fun dismissedListIsDropped() {
        val model = model()
        onMain {
            model.beginReview(complete)
            model.freeze(complete, EventFilter())
            model.discard()
            assertFalse(model.confirm())
        }
        export(model, complete)

        assertEquals(ExportResult.ReviewLost, await(model))
        assertFalse(file.exists())
    }

    @Test
    fun recordsReadableAgainStayOutUntilAdded() {
        val model = model()
        onMain {
            model.beginReview(stopped)
            // The storage works again, and the screen offers the whole history to the open review.
            model.beginReview(complete)
            assertEquals(2, model.review(EventFilter())?.notListed(complete.events))
            model.freeze(complete, EventFilter())
            assertEquals(listOf(stored(3)), model.pending?.records)
            assertEquals(2, model.pending?.notListed)

            model.reviewAll(complete)
            model.freeze(complete, EventFilter())
            assertEquals(reviewed, model.pending?.records)
            assertEquals(0, model.pending?.notListed)
        }
    }

    @Test
    fun restoredReviewStillLeavesOutWhatWasNotListed() {
        val saved = SavedStateHandle()
        val first = model(saved)
        onMain { first.beginReview(HistorySnapshot(listOf(stored(3), stored(1)), unreadableCount = 1, loading = false)) }

        val restored = model(copy(saved))
        onMain {
            restored.beginReview(HistorySnapshot(later, loading = false))
            assertEquals(listOf(stored(3), stored(1)), restored.review(EventFilter())?.candidates(later))
            assertEquals(2, restored.review(EventFilter())?.notListed(later))
        }
    }

    @Test
    fun outageThatListedNothingDoesNotBeginAReview() {
        val model = model()
        onMain {
            model.beginReview(HistorySnapshot(unreadableCount = 3, loading = false, stopped = true))
            assertNull(model.review(EventFilter()))
            model.beginReview(HistorySnapshot())
            assertNull(model.review(EventFilter()))
            model.beginReview(complete)
            assertEquals(0, model.review(EventFilter())?.notListed(complete.events))
        }
    }

    @Test
    fun secondTapOnConfirmKeepsTheList() {
        val model = model()
        onMain { model.beginReview(complete) }
        confirm(model, complete)
        onMain { assertFalse(model.confirm()) }
        export(model, complete)

        assertEquals(ExportResult.Done(3), await(model))
    }

    @Test
    fun incompleteListIsNotRebuiltAfterRecreation() {
        val saved = SavedStateHandle()
        val first = model(saved)
        onMain { first.beginReview(stopped) }
        confirm(first, stopped)

        val restored = model(copy(saved))
        export(restored, complete)

        assertEquals(ExportResult.ReviewLost, await(restored))
        assertFalse(file.exists())
    }

    @Test
    fun rebuildAfterRecreationNeedsEveryReviewedRecord() {
        val saved = SavedStateHandle()
        val first = model(saved)
        onMain { first.beginReview(complete) }
        confirm(first, complete)

        val restored = model(copy(saved))
        export(restored, HistorySnapshot(later - stored(2), loading = false))

        assertEquals(ExportResult.ReviewLost, await(restored))
        assertFalse(file.exists())
    }

    @Test
    fun rebuildAfterRecreationNeedsTheWholeHistory() {
        val saved = SavedStateHandle()
        val first = model(saved)
        onMain { first.beginReview(complete) }
        confirm(first, complete)

        val restored = model(copy(saved))
        export(restored, HistorySnapshot(later, loading = true, stopped = true))

        assertEquals(ExportResult.ReviewLost, await(restored))
        assertFalse(file.exists())
    }

    @Test
    fun writeFailureIsReported() {
        val model = model()
        onMain {
            model.beginReview(complete)
        }
        confirm(model, complete)
        export(model, complete, target = File(context.cacheDir, "missing-${UUID.randomUUID()}/out.jsonl"))

        assertEquals(ExportResult.Failed, await(model))
    }

    private fun model(saved: SavedStateHandle = SavedStateHandle()): ExportViewModel {
        lateinit var model: ExportViewModel
        onMain { model = ExportViewModel(context.contentResolver, false, saved) }
        return model
    }

    private fun confirm(model: ExportViewModel, snapshot: HistorySnapshot) = onMain {
        model.freeze(snapshot, EventFilter())
        model.confirm()
    }

    private fun copy(saved: SavedStateHandle) =
        SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })

    private fun export(model: ExportViewModel, history: HistorySnapshot, target: File = file) =
        export(model, flowOf(history), target)

    private fun export(model: ExportViewModel, history: Flow<HistorySnapshot>, target: File = file) = onMain {
        model.export(Uri.fromFile(target), history, EventFilter())
    }

    private fun await(model: ExportViewModel): ExportResult? {
        val deadline = System.currentTimeMillis() + 10_000
        var result: ExportResult? = null
        while (System.currentTimeMillis() < deadline) {
            onMain { result = model.result }
            if (result != ExportResult.Writing) break
            Thread.sleep(20)
        }
        return result
    }

    private fun assertFileHolds(vararg events: StoredEvent) {
        val expected = ByteArrayOutputStream().also { JsonlExporter.write(events.toList(), it) }
        assertArrayEquals(expected.toByteArray(), file.readBytes())
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    // Record 2 comes from another app and record 1 is a removal, for the scope tests.
    private fun stored(seq: Long) = StoredEvent(
        seq,
        CapturedEvent(
            id = "id$seq", type = if (seq == 1L) EventType.REMOVED else EventType.POSTED, capturedAt = 1000 + seq, timezoneId = "UTC",
            utcOffsetSeconds = 0, packageName = if (seq == 2L) "com.example.b" else "com.example.a", appLabel = null, key = "k",
            notificationId = 1, tag = null, groupKey = null, group = null, isGroupSummary = false,
            channelId = null, flags = 0, category = null, postTime = 1000, notificationWhen = 0,
            removalReason = null, template = null,
            text = NotificationText(text = "line\nbreak\u00a0$seq"), extras = emptyList(),
        ),
        null,
    )
}
