package skobkin.bankrobber.capture

import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType

/** Turns a delivered `StatusBarNotification` into the recorded form. Not for the main thread. */
class NotificationExtractor(context: Context) {
    private val packageManager = context.applicationContext.packageManager

    /** [removalCode] is the platform's `REASON_*` value, only for [EventType.REMOVED]. */
    fun extract(
        sbn: StatusBarNotification,
        type: EventType,
        stamp: CaptureStamp,
        removalCode: Int? = null,
    ): CapturedEvent {
        val notification = sbn.notification
        val raw = RawNotification(
            packageName = sbn.packageName,
            key = sbn.key,
            notificationId = sbn.id,
            tag = sbn.tag,
            groupKey = sbn.groupKey,
            group = notification.group,
            channelId = notification.channelId,
            flags = notification.flags,
            category = notification.category,
            postTime = sbn.postTime,
            notificationWhen = notification.`when`,
            tickerText = notification.tickerText,
            extras = notification.extras?.let(::BundleExtras),
        )
        return assembleEvent(raw, type, stamp, appLabel(sbn.packageName), removalCode)
    }

    // Fails for packages without a launcher entry, which package visibility hides from us.
    private fun appLabel(packageName: String): String? = runCatching {
        packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString()
    }.getOrNull()

    private class BundleExtras(private val bundle: Bundle) : Extras {
        override fun names(): Set<String?> = bundle.keySet()

        @Suppress("DEPRECATION") // The typed getters cannot report the type of an unknown value.
        override fun get(name: String): Any? = bundle.get(name)

        override fun nested(value: Any?): Extras? = (value as? Bundle)?.let(::BundleExtras)

        override fun personName(value: Any?): CharSequence? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) (value as? Person)?.name else null
    }
}
