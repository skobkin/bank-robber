package skobkin.bankrobber.capture

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import skobkin.bankrobber.model.EventType

/** What the listener needs from the application object. */
interface CaptureHost {
    val recorder: NotificationRecorder
    val listenerMonitor: ListenerMonitor
}

/**
 * Forwards callbacks to the recorder and nothing else; it never touches the notifications.
 *
 * The platform dispatches each event to a single overload, which forwards to the shorter ones by
 * default. Exactly one per event type is overridden, so every callback is recorded once.
 */
class NotificationCollectorService : NotificationListenerService() {
    private val host get() = application as CaptureHost
    private val extractor by lazy { NotificationExtractor(applicationContext) }

    override fun onListenerConnected() = contain { host.listenerMonitor.onConnected() }

    // Also reached from onDestroy.
    override fun onListenerDisconnected() = contain { host.listenerMonitor.onDisconnected() }

    override fun onNotificationPosted(sbn: StatusBarNotification?) = contain {
        if (sbn != null) record(sbn, EventType.POSTED)
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
        reason: Int,
    ) = contain {
        if (sbn != null) record(sbn, EventType.REMOVED, reason)
    }

    private fun record(sbn: StatusBarNotification, type: EventType, removalCode: Int? = null) {
        val extractor = extractor
        host.recorder.record(sbn.packageName) { stamp ->
            extractor.extract(sbn, type, stamp, removalCode)
        }
    }

    // An exception escaping a callback would crash the process. Recording failures are reported by
    // the recorder; only a failure to reach it ends up here.
    private inline fun contain(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
        }
    }
}
