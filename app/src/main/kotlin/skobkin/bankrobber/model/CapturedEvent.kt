package skobkin.bankrobber.model

import kotlinx.serialization.Serializable

@Serializable
enum class EventType { POSTED, REMOVED }

/**
 * One delivered listener callback, exactly as captured. Immutable once recorded.
 *
 * This is the at-rest payload format. Records already stored on a phone must stay readable, so new
 * fields need a default value and existing fields must not be renamed.
 */
@Serializable
data class CapturedEvent(
    val id: String,
    val type: EventType,
    /** Epoch milliseconds at which the callback was delivered. */
    val capturedAt: Long,
    val timezoneId: String,
    val utcOffsetSeconds: Int,
    val packageName: String,
    val appLabel: String?,
    val key: String,
    val notificationId: Int,
    val tag: String?,
    /** `StatusBarNotification.getGroupKey()`. */
    val groupKey: String?,
    /** `Notification.getGroup()`. */
    val group: String?,
    val isGroupSummary: Boolean,
    val channelId: String?,
    val flags: Int,
    val category: String?,
    val postTime: Long,
    /** `Notification.when`. */
    val notificationWhen: Long,
    /** Null for posted events and when the platform gave no reason. */
    val removalReason: RemovalReason?,
    /** `Notification.EXTRA_TEMPLATE`, the style class name. */
    val template: String?,
    val text: NotificationText,
    /** Every key present in the notification extras with the type of its value, never the value. */
    val extras: List<ExtraInfo>,
)

@Serializable
data class RemovalReason(
    val code: Int,
    /** Constant name without the `REASON_` prefix, or `UNKNOWN` for codes this build does not know. */
    val name: String,
)

/** Null means the field was absent, null or unreadable; an empty string is a real empty value. */
@Serializable
data class NotificationText(
    val title: String? = null,
    val titleBig: String? = null,
    val text: String? = null,
    val bigText: String? = null,
    val subText: String? = null,
    val summaryText: String? = null,
    val infoText: String? = null,
    val textLines: List<String?>? = null,
    val tickerText: String? = null,
    val conversationTitle: String? = null,
    val messages: List<StyledMessage>? = null,
    val historicMessages: List<StyledMessage>? = null,
)

/** One `Notification.MessagingStyle` message. */
@Serializable
data class StyledMessage(
    val text: String?,
    val timestamp: Long?,
    val sender: String?,
)

@Serializable
data class ExtraInfo(
    val name: String,
    /** Class name, `null` for a null value, or `unreadable` when it could not be read. */
    val type: String,
)
