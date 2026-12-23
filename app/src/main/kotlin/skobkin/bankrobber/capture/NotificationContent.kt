package skobkin.bankrobber.capture

import android.app.Notification
import android.service.notification.NotificationListenerService
import java.util.TimeZone
import java.util.UUID
import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.ExtraInfo
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.RemovalReason
import skobkin.bankrobber.model.StyledMessage

/** Read on the callback thread, so that queueing does not distort it. */
data class CaptureStamp(
    val capturedAt: Long,
    val timezoneId: String,
    val utcOffsetSeconds: Int,
) {
    companion object {
        fun now(): CaptureStamp {
            val time = System.currentTimeMillis()
            val zone = TimeZone.getDefault()
            return CaptureStamp(time, zone.id, zone.getOffset(time) / 1000)
        }
    }
}

/** The part of `android.os.Bundle` that extraction needs. Any call may throw. */
internal interface Extras {
    fun names(): Set<String?>

    operator fun get(name: String): Any?

    /** [value] as extras of its own when it is a bundle, otherwise null. */
    fun nested(value: Any?): Extras?

    /** The name of [value] when it is an `android.app.Person`, otherwise null. */
    fun personName(value: Any?): CharSequence?
}

/** A `StatusBarNotification` reduced to what is recorded. */
internal data class RawNotification(
    val packageName: String,
    val key: String,
    val notificationId: Int,
    val tag: String?,
    val groupKey: String?,
    val group: String?,
    val channelId: String?,
    val flags: Int,
    val category: String?,
    val postTime: Long,
    val notificationWhen: Long,
    val tickerText: CharSequence?,
    val extras: Extras?,
)

internal fun assembleEvent(
    raw: RawNotification,
    type: EventType,
    stamp: CaptureStamp,
    appLabel: String?,
    removalCode: Int? = null,
): CapturedEvent {
    // Read before the fields: up to API 32 the first access to a bundle holding a class unknown to
    // us throws, and the fields must not be what pays for that.
    val extrasFailed = raw.extras.failsFirstAccess()
    return CapturedEvent(
        id = UUID.randomUUID().toString(),
        type = type,
        capturedAt = stamp.capturedAt,
        timezoneId = stamp.timezoneId,
        utcOffsetSeconds = stamp.utcOffsetSeconds,
        packageName = raw.packageName,
        appLabel = appLabel,
        key = raw.key,
        notificationId = raw.notificationId,
        tag = raw.tag,
        groupKey = raw.groupKey,
        group = raw.group,
        isGroupSummary = raw.flags and Notification.FLAG_GROUP_SUMMARY != 0,
        channelId = raw.channelId,
        flags = raw.flags,
        category = raw.category,
        postTime = raw.postTime,
        notificationWhen = raw.notificationWhen,
        removalReason = removalCode?.let(::removalReason),
        template = raw.extras.string(Notification.EXTRA_TEMPLATE),
        text = readText(raw.extras, raw.tickerText),
        extras = describe(raw.extras, extrasFailed),
    )
}

// Every read is guarded on its own: the values come from another app and one bad value must not
// cost the others.
private fun <T> guarded(read: () -> T): T? = runCatching(read).getOrNull()

private fun Extras?.failsFirstAccess(): Boolean = this != null && runCatching { names() }.isFailure

private fun Extras?.value(name: String): Any? = this?.let { guarded { it[name] } }

private fun Any?.asText(): String? = guarded { (this as? CharSequence)?.toString() }

private fun Extras?.string(name: String): String? = value(name).asText()

private fun readText(extras: Extras?, tickerText: CharSequence?): NotificationText = NotificationText(
    title = extras.string(Notification.EXTRA_TITLE),
    titleBig = extras.string(Notification.EXTRA_TITLE_BIG),
    text = extras.string(Notification.EXTRA_TEXT),
    bigText = extras.string(Notification.EXTRA_BIG_TEXT),
    subText = extras.string(Notification.EXTRA_SUB_TEXT),
    summaryText = extras.string(Notification.EXTRA_SUMMARY_TEXT),
    infoText = extras.string(Notification.EXTRA_INFO_TEXT),
    textLines = guarded {
        (extras.value(Notification.EXTRA_TEXT_LINES) as? Array<*>)?.map { it.asText() }
    },
    tickerText = tickerText.asText(),
    conversationTitle = extras.string(Notification.EXTRA_CONVERSATION_TITLE),
    messages = readMessages(extras, Notification.EXTRA_MESSAGES),
    historicMessages = readMessages(extras, Notification.EXTRA_HISTORIC_MESSAGES),
)

// The keys inside a message bundle are those of Notification.MessagingStyle.Message, which does
// not publish them.
private fun readMessages(extras: Extras?, name: String): List<StyledMessage>? = guarded {
    (extras.value(name) as? Array<*>)?.mapNotNull { element ->
        val message = guarded { extras?.nested(element) } ?: return@mapNotNull null
        message.failsFirstAccess()
        val person = message.value("sender_person")
        StyledMessage(
            text = message.string("text"),
            timestamp = message.value("time") as? Long,
            sender = guarded { message.personName(person) }.asText() ?: message.string("sender"),
        )
    }
}

/**
 * Recorded among the extras, under the empty name, when the bundle could not be read as a whole, so
 * that absent fields are not taken to mean that the source sent none. Up to API 32 some entries may
 * still be listed next to it: those read before the failure.
 */
private val UNREADABLE_BUNDLE = ExtraInfo("", "unreadable")

private fun describe(extras: Extras?, failed: Boolean): List<ExtraInfo> {
    if (extras == null) return emptyList()
    val names = guarded { extras.names().filterNotNull().sorted() }
    val entries = names.orEmpty().map { name ->
        val type = runCatching { extras[name]?.javaClass?.name ?: "null" }.getOrDefault("unreadable")
        ExtraInfo(name, type)
    }
    return if (failed || names == null) listOf(UNREADABLE_BUNDLE) + entries else entries
}

// The constants are inlined at compile time, so naming newer ones is safe on older releases.
@Suppress("InlinedApi")
private val REMOVAL_REASONS: Map<Int, String> = mapOf(
    NotificationListenerService.REASON_CLICK to "CLICK",
    NotificationListenerService.REASON_CANCEL to "CANCEL",
    NotificationListenerService.REASON_CANCEL_ALL to "CANCEL_ALL",
    NotificationListenerService.REASON_ERROR to "ERROR",
    NotificationListenerService.REASON_PACKAGE_CHANGED to "PACKAGE_CHANGED",
    NotificationListenerService.REASON_USER_STOPPED to "USER_STOPPED",
    NotificationListenerService.REASON_PACKAGE_BANNED to "PACKAGE_BANNED",
    NotificationListenerService.REASON_APP_CANCEL to "APP_CANCEL",
    NotificationListenerService.REASON_APP_CANCEL_ALL to "APP_CANCEL_ALL",
    NotificationListenerService.REASON_LISTENER_CANCEL to "LISTENER_CANCEL",
    NotificationListenerService.REASON_LISTENER_CANCEL_ALL to "LISTENER_CANCEL_ALL",
    NotificationListenerService.REASON_GROUP_SUMMARY_CANCELED to "GROUP_SUMMARY_CANCELED",
    NotificationListenerService.REASON_GROUP_OPTIMIZATION to "GROUP_OPTIMIZATION",
    NotificationListenerService.REASON_PACKAGE_SUSPENDED to "PACKAGE_SUSPENDED",
    NotificationListenerService.REASON_PROFILE_TURNED_OFF to "PROFILE_TURNED_OFF",
    NotificationListenerService.REASON_UNAUTOBUNDLED to "UNAUTOBUNDLED",
    NotificationListenerService.REASON_CHANNEL_BANNED to "CHANNEL_BANNED",
    NotificationListenerService.REASON_SNOOZED to "SNOOZED",
    NotificationListenerService.REASON_TIMEOUT to "TIMEOUT",
    NotificationListenerService.REASON_CHANNEL_REMOVED to "CHANNEL_REMOVED",
    NotificationListenerService.REASON_CLEAR_DATA to "CLEAR_DATA",
    NotificationListenerService.REASON_ASSISTANT_CANCEL to "ASSISTANT_CANCEL",
    NotificationListenerService.REASON_LOCKDOWN to "LOCKDOWN",
    NotificationListenerService.REASON_BUNDLE_DISMISSED to "BUNDLE_DISMISSED",
)

internal fun removalReason(code: Int): RemovalReason =
    RemovalReason(code, REMOVAL_REASONS[code] ?: "UNKNOWN")
