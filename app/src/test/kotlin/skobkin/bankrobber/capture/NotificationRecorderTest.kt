package skobkin.bankrobber.capture

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import skobkin.bankrobber.diagnostics.IssueKind
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.settings.AppSettings

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationRecorderTest {
    private val bank = "com.example.bank"
    private val enabled = AppSettings(collectionEnabled = true, selectedPackages = setOf(bank))

    private val settings = MutableStateFlow<AppSettings?>(enabled)
    private val events = FakeEvents()
    private val issues = FakeIssues()
    private val extracted = mutableListOf<String>()
    private var time = 1000L
    private var onSaved: () -> Unit = {}

    private fun TestScope.recorder(scope: CoroutineScope = backgroundScope) = NotificationRecorder(
        settings, events, issues, scope, { onSaved() }, StandardTestDispatcher(testScheduler),
    ) { CaptureStamp(time, "UTC", 0) }

    private fun NotificationRecorder.post(
        title: String,
        packageName: String = bank,
        key: String = "key",
    ) = record(packageName) { stamp ->
        extracted += title
        assembleEvent(
            raw(MapExtras(mapOf("android.title" to title)), packageName, key),
            EventType.POSTED, stamp, appLabel = null,
        )
    }

    private fun titles() = events.appended.map(CapturedEvent::text).map { it.title }

    @Test
    fun rejectedPackagesAreNeverExtracted() = runTest {
        val recorder = recorder()
        recorder.post("other", packageName = "com.example.chat")
        settings.value = enabled.copy(collectionEnabled = false)
        recorder.post("disabled")
        settings.value = AppSettings(collectionEnabled = true)
        recorder.post("empty allowlist")
        runCurrent()

        assertEquals(emptyList<String>(), extracted)
        assertEquals(0, events.appended.size)
    }

    @Test
    fun eventsWaitForLateSettings() = runTest {
        settings.value = null
        val recorder = recorder()
        recorder.post("first")
        recorder.post("other", packageName = "com.example.chat")
        time = 2000
        runCurrent()
        assertEquals(emptyList<String>(), extracted)

        settings.value = enabled
        recorder.post("second")
        runCurrent()

        assertEquals(listOf("first", "second"), titles())
        assertEquals(listOf("first", "second"), extracted)
        assertEquals(listOf(1000L, 2000L), events.appended.map { it.capturedAt })
    }

    @Test
    fun lateSettingsMayRejectEverything() = runTest {
        settings.value = null
        val recorder = recorder()
        recorder.post("queued")
        settings.value = AppSettings()
        runCurrent()

        assertEquals(emptyList<String>(), extracted)
    }

    @Test
    fun identicalContentAndKeyInOneMillisecondStaySeparateAndOrdered() = runTest {
        val recorder = recorder()
        repeat(3) { recorder.post("same") }
        recorder.post("update", key = "key")
        runCurrent()

        assertEquals(listOf("same", "same", "same", "update"), titles())
        assertEquals(4, events.appended.map { it.id }.toSet().size)
        assertEquals(setOf("key"), events.appended.map { it.key }.toSet())
        assertEquals(setOf(1000L), events.appended.map { it.capturedAt }.toSet())
    }

    @Test
    fun burstLosesNothing() = runTest {
        val recorder = recorder()
        val expected = List(10_000) { "$it" }
        expected.forEach { recorder.post(it) }
        runCurrent()

        assertEquals(expected, titles())
    }

    @Test
    fun failedAppendDoesNotStopLaterEvents() = runTest {
        events.beforeAppend = { if (it.text.title == "bad") throw IllegalStateException() }
        val recorder = recorder()
        listOf("one", "bad", "two").forEach { recorder.post(it) }
        runCurrent()

        assertEquals(listOf("one", "two"), titles())
        assertEquals(listOf(IssueKind.EVENT_NOT_SAVED), issues.reported)
    }

    @Test
    fun foreignCancellationDoesNotEndTheConsumer() = runTest {
        events.beforeAppend = { if (it.text.title == "bad") throw CancellationException() }
        val recorder = recorder()
        listOf("bad", "next").forEach { recorder.post(it) }
        runCurrent()

        assertEquals(listOf("next"), titles())
        assertEquals(listOf(IssueKind.EVENT_NOT_SAVED), issues.reported)
    }

    @Test
    fun cancellingTheScopeIsNotReportedAsFailure() = runTest {
        events.beforeAppend = { awaitCancellation() }
        val scope = CoroutineScope(Job())
        val recorder = recorder(scope)
        recorder.post("pending")
        runCurrent()
        scope.cancel()
        runCurrent()

        assertEquals(emptyList<IssueKind>(), issues.reported)
    }

    @Test
    fun failedExtractionDoesNotStopLaterEvents() = runTest {
        val recorder = recorder()
        recorder.record(bank) { throw IllegalStateException() }
        recorder.post("next")
        runCurrent()

        assertEquals(listOf("next"), titles())
        assertEquals(listOf(IssueKind.CAPTURE_FAILED), issues.reported)
    }

    @Test
    fun eachStoredEventIsAnnouncedOnce() = runTest {
        var announced = 0
        onSaved = { announced++ }
        val recorder = recorder()
        recorder.post("first")
        recorder.post("second")
        recorder.post("other", packageName = "com.example.chat")
        runCurrent()

        assertEquals(2, announced)
    }

    @Test
    fun anEventThatWasNotStoredIsNotAnnounced() = runTest {
        var announced = 0
        onSaved = { announced++ }
        events.beforeAppend = { if (it.text.title == "lost") throw IllegalStateException() }
        val recorder = recorder()
        recorder.post("lost")
        recorder.post("kept")
        runCurrent()

        assertEquals(1, announced)
    }

    @Test
    fun aFailureOfTheAnnouncementHarmsNothing() = runTest {
        var announced = 0
        onSaved = {
            announced++
            throw if (announced == 1) IllegalStateException() else CancellationException()
        }
        val recorder = recorder()
        recorder.post("first")
        recorder.post("second")
        recorder.post("third")
        runCurrent()

        assertEquals(listOf("first", "second", "third"), titles())
        assertEquals(3, announced)
        assertEquals(emptyList<IssueKind>(), issues.reported)
    }
}
