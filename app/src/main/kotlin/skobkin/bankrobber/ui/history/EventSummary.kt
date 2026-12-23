package skobkin.bankrobber.ui.history

import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.StoredEvent

fun CapturedEvent.appName(): String = appLabel?.takeIf { it.isNotBlank() } ?: packageName

fun NotificationText.displayTitle(): String? =
    sequenceOf(title, titleBig, conversationTitle).firstOrNull { !it.isNullOrBlank() }

/** First non-blank body field; for conversations the newest message. */
fun NotificationText.preview(): String? = sequence {
    yield(text)
    yield(bigText)
    textLines?.let { yieldAll(it) }
    messages?.let { list -> yieldAll(list.asReversed().map { it.text }) }
    yield(subText)
    yield(summaryText)
    yield(infoText)
    yield(tickerText)
}.firstOrNull { !it.isNullOrBlank() }

/** Source apps present in [events] as package to display name, sorted by name. */
fun sourceApps(events: List<StoredEvent>): List<Pair<String, String>> =
    events.distinctBy { it.event.packageName }
        .map { it.event.packageName to it.event.appName() }
        .sortedBy { it.second.lowercase() }
