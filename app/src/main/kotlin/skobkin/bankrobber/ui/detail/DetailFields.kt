package skobkin.bankrobber.ui.detail

import skobkin.bankrobber.model.CapturedEvent
import skobkin.bankrobber.model.StyledMessage
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

sealed interface DetailValue {
    data object Null : DetailValue
    data object EmptyList : DetailValue

    /** [value] is shown unmodified; it may be empty. */
    data class Text(val value: String) : DetailValue
}

/** Names follow the captured model, so they are identifiers and not translated. */
data class DetailField(val name: String, val value: DetailValue)

// "uuuu" as in the export: "yyyy" would show a year before 1 as an ordinary one.
private val iso = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSxxx")

private fun timestamp(millis: Long, offsetSeconds: Int): String = try {
    val offset = ZoneOffset.ofTotalSeconds(offsetSeconds)
    "$millis (${iso.format(Instant.ofEpochMilli(millis).atOffset(offset))})"
} catch (_: java.time.DateTimeException) {
    millis.toString()
}

fun detailFields(event: CapturedEvent): List<DetailField> = buildList {
    fun field(name: String, value: Any?) {
        add(DetailField(name, if (value == null) DetailValue.Null else DetailValue.Text(value.toString())))
    }
    fun time(name: String, millis: Long?) = field(name, millis?.let { timestamp(it, event.utcOffsetSeconds) })
    fun <T> list(name: String, items: List<T>?, item: (String, T) -> Unit) {
        when {
            items == null -> field(name, null)
            items.isEmpty() -> add(DetailField(name, DetailValue.EmptyList))
            else -> items.forEachIndexed { index, value -> item("$name[$index]", value) }
        }
    }
    fun messages(name: String, items: List<StyledMessage>?) = list(name, items) { prefix, message ->
        field("$prefix.text", message.text)
        time("$prefix.timestamp", message.timestamp)
        field("$prefix.sender", message.sender)
    }

    val text = event.text
    field("title", text.title)
    field("titleBig", text.titleBig)
    field("text", text.text)
    field("bigText", text.bigText)
    field("subText", text.subText)
    field("summaryText", text.summaryText)
    field("infoText", text.infoText)
    list("textLines", text.textLines) { name, line -> field(name, line) }
    field("tickerText", text.tickerText)
    field("conversationTitle", text.conversationTitle)
    messages("messages", text.messages)
    messages("historicMessages", text.historicMessages)

    field("id", event.id)
    field("type", event.type)
    time("capturedAt", event.capturedAt)
    field("timezoneId", event.timezoneId)
    field("utcOffsetSeconds", event.utcOffsetSeconds)
    field("packageName", event.packageName)
    field("appLabel", event.appLabel)
    field("key", event.key)
    field("notificationId", event.notificationId)
    field("tag", event.tag)
    field("groupKey", event.groupKey)
    field("group", event.group)
    field("isGroupSummary", event.isGroupSummary)
    field("channelId", event.channelId)
    field("flags", event.flags)
    field("category", event.category)
    time("postTime", event.postTime)
    time("notificationWhen", event.notificationWhen)
    field("removalReason.code", event.removalReason?.code)
    field("removalReason.name", event.removalReason?.name)
    field("template", event.template)
    list("extras", event.extras) { name, extra -> field("$name ${extra.name}", extra.type) }
}
