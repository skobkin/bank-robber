package skobkin.bankrobber.export

import kotlinx.serialization.Serializable
import skobkin.bankrobber.model.NotificationText
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.model.StyledMessage
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

// The public JSONL schema, documented in docs/export.md. Deliberately separate from the storage
// model: names and order here change only together with JsonlExporter.SCHEMA_VERSION.

@Serializable
internal data class ExportRecord(
    val schemaVersion: Int,
    val id: String,
    val type: String,
    val capturedAt: Long,
    val capturedAtIso: String?,
    val timezoneId: String,
    val utcOffsetSeconds: Int,
    val packageName: String,
    val appLabel: String?,
    val key: String,
    val notificationId: Int,
    val tag: String?,
    val groupKey: String?,
    val group: String?,
    val isGroupSummary: Boolean,
    val channelId: String?,
    val flags: Int,
    val category: String?,
    val postTime: Long,
    val postTimeIso: String?,
    val notificationWhen: Long,
    val notificationWhenIso: String?,
    val removalReason: ExportRemovalReason?,
    val template: String?,
    val text: ExportText,
    val extras: List<ExportExtra>,
    val comment: String?,
)

@Serializable
internal data class ExportRemovalReason(val code: Int, val name: String)

@Serializable
internal data class ExportText(
    val title: String?,
    val titleBig: String?,
    val text: String?,
    val bigText: String?,
    val subText: String?,
    val summaryText: String?,
    val infoText: String?,
    val textLines: List<String?>?,
    val tickerText: String?,
    val conversationTitle: String?,
    val messages: List<ExportMessage>?,
    val historicMessages: List<ExportMessage>?,
)

@Serializable
internal data class ExportMessage(val text: String?, val timestamp: Long?, val sender: String?)

@Serializable
internal data class ExportExtra(val name: String, val type: String)

// Milliseconds are always printed; a zero offset is written as +00:00.
private val ISO_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSxxxxx", Locale.ROOT)

// A value with no four-digit-year ISO form (the source app controls `when`) or an offset beyond
// +-18 h costs only the readable field: the raw numbers are exported and the export goes on.
private fun formatIso(epochMillis: Long, offsetSeconds: Int): String? = try {
    val time = Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.ofTotalSeconds(offsetSeconds))
    if (time.year in 0..9999) ISO_FORMAT.format(time) else null
} catch (_: DateTimeException) {
    null
}

internal fun StoredEvent.toExportRecord(): ExportRecord {
    val event = event
    // All timestamps of a record use the offset in effect when it was captured.
    fun iso(epochMillis: Long): String? = formatIso(epochMillis, event.utcOffsetSeconds)

    return ExportRecord(
        schemaVersion = JsonlExporter.SCHEMA_VERSION,
        id = event.id,
        type = event.type.name,
        capturedAt = event.capturedAt,
        capturedAtIso = iso(event.capturedAt),
        timezoneId = event.timezoneId,
        utcOffsetSeconds = event.utcOffsetSeconds,
        packageName = event.packageName,
        appLabel = event.appLabel,
        key = event.key,
        notificationId = event.notificationId,
        tag = event.tag,
        groupKey = event.groupKey,
        group = event.group,
        isGroupSummary = event.isGroupSummary,
        channelId = event.channelId,
        flags = event.flags,
        category = event.category,
        postTime = event.postTime,
        postTimeIso = iso(event.postTime),
        notificationWhen = event.notificationWhen,
        // 0 was set by the app to mean "no time". An app that sets nothing gets the current time.
        notificationWhenIso = event.notificationWhen.takeIf { it != 0L }?.let(::iso),
        removalReason = event.removalReason?.let { ExportRemovalReason(it.code, it.name) },
        template = event.template,
        text = event.text.toExport(),
        extras = event.extras.map { ExportExtra(it.name, it.type) },
        comment = comment,
    )
}

private fun NotificationText.toExport() = ExportText(
    title = title,
    titleBig = titleBig,
    text = text,
    bigText = bigText,
    subText = subText,
    summaryText = summaryText,
    infoText = infoText,
    textLines = textLines,
    tickerText = tickerText,
    conversationTitle = conversationTitle,
    messages = messages?.map { it.toExport() },
    historicMessages = historicMessages?.map { it.toExport() },
)

private fun StyledMessage.toExport() = ExportMessage(text, timestamp, sender)
