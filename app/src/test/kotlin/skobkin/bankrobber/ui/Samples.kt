package skobkin.bankrobber.ui

import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.StoredEvent

fun stored(
    seq: Long,
    packageName: String = "com.example.a",
    type: EventType = EventType.POSTED,
    text: NotificationText = NotificationText(),
) = StoredEvent(
    seq,
    CapturedEvent(
        id = "id$seq", type = type, capturedAt = 1000, timezoneId = "UTC", utcOffsetSeconds = 0,
        packageName = packageName, appLabel = null, key = "k", notificationId = 1, tag = null,
        groupKey = null, group = null, isGroupSummary = false, channelId = null, flags = 0,
        category = null, postTime = 1000, notificationWhen = 0, removalReason = null, template = null,
        text = text, extras = emptyList(),
    ),
    null,
)
