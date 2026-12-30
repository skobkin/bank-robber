package skobkin.bankrobber.capture

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import skobkin.bankrobber.diagnostics.IssueKind
import skobkin.bankrobber.diagnostics.IssueLog
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.settings.AppSettings
import skobkin.bankrobber.storage.EventRepository

/**
 * Takes listener callbacks to storage, one at a time and in the order they were delivered.
 * [scope] must live as long as the process.
 */
class NotificationRecorder(
    private val settings: StateFlow<AppSettings?>,
    private val events: EventRepository,
    private val issues: IssueLog,
    scope: CoroutineScope,
    /** After each event that was stored. Must not block. */
    private val onSaved: () -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> CaptureStamp = CaptureStamp::now,
) {
    private class Pending(
        val packageName: String,
        val stamp: CaptureStamp,
        /** False when the settings were not loaded yet, so the allowlist is still to be applied. */
        val accepted: Boolean,
        val extract: (CaptureStamp) -> CapturedEvent,
    )

    // Unlimited: a burst must never cost events.
    private val queue = Channel<Pending>(Channel.UNLIMITED)

    init {
        scope.launch(dispatcher) {
            for (pending in queue) process(pending)
        }
    }

    /**
     * Called on the listener callback thread; does no I/O. [extract] is the only access to the
     * notification's content and is invoked only for accepted packages, off the calling thread.
     */
    fun record(packageName: String, extract: (CaptureStamp) -> CapturedEvent) {
        try {
            val current = settings.value
            if (current != null && !current.accepts(packageName)) return
            queue.trySend(Pending(packageName, clock(), current != null, extract))
        } catch (e: Exception) {
            issues.report(IssueKind.CAPTURE_FAILED, e)
        }
    }

    private suspend fun process(pending: Pending) {
        if (!pending.accepted && !settings.filterNotNull().first().accepts(pending.packageName)) return
        val event = attempt(IssueKind.CAPTURE_FAILED) { pending.extract(pending.stamp) } ?: return
        attempt(IssueKind.EVENT_NOT_SAVED) { events.append(event) } ?: return
        try {
            onSaved()
        } catch (_: Throwable) {
            // The event is stored, so this is no failure of recording.
            currentCoroutineContext().ensureActive()
        }
    }

    private suspend inline fun <T> attempt(failure: IssueKind, block: () -> T): T? =
        try {
            block()
        } catch (e: Throwable) {
            // Rethrows when this consumer is being cancelled. A CancellationException leaking out
            // of a callee must not end the only consumer.
            currentCoroutineContext().ensureActive()
            issues.report(failure, e)
            null
        }
}
