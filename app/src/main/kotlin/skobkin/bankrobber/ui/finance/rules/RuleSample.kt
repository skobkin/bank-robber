package skobkin.bankrobber.ui.finance.rules

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.rules.Fragment
import skobkin.bankrobber.finance.rules.SourceField
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.model.EventType
import skobkin.bankrobber.model.StoredEvent
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.HistorySnapshot
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.transactions.missingEvidenceText
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.EventSummary

private fun fieldText(field: SourceField): Int = when (field) {
    SourceField.TITLE -> R.string.rules_field_title
    SourceField.TITLE_BIG -> R.string.rules_field_title_big
    SourceField.TEXT -> R.string.rules_field_text
    SourceField.BIG_TEXT -> R.string.rules_field_big_text
    SourceField.TEXT_LINES -> R.string.rules_field_text_lines
    SourceField.SUB_TEXT -> R.string.rules_field_sub_text
    SourceField.CHANNEL_ID -> R.string.rules_field_channel
    SourceField.FOUND_MERCHANT -> R.string.rules_group_merchant
}

/** Why nothing of the chosen notification can be shown; null is one that is still read. */
@StringRes
internal fun noSampleText(sample: EventLookup?): Int = when (sample) {
    null -> R.string.history_loading
    EventLookup.Missing -> R.string.rules_sample_deleted
    else -> missingEvidenceText(sample)
}

/** The notification the rule is tried on, field by field. Tapping a line offers to use it. */
@Composable
internal fun SampleSection(
    form: Form,
    marks: List<Pair<Fragment, Value>>,
    unclear: List<Pair<Fragment, Value>>,
    transfer: Boolean,
    onChoose: () -> Unit,
) {
    val model = form.model
    SectionTitle(stringResource(R.string.rules_section_sample))
    OutlinedButton(onClick = onChoose) {
        Text(
            stringResource(if (model.sampleId == null) R.string.rules_sample_choose else R.string.rules_sample_other),
        )
    }
    if (model.sampleId == null) {
        Hint(stringResource(R.string.rules_sample_hint))
        return
    }
    val sample = model.sample
    if (sample !is EventLookup.Found) {
        Text(stringResource(noSampleText(sample)))
        if (sample == EventLookup.Unavailable) {
            TextButton(onClick = model::loadSample) { Text(stringResource(R.string.retry)) }
        }
        return
    }
    val event = sample.event.event
    Hint(formatTime(event.capturedAt))
    val blocks = remember(event, marks, unclear) { sampleBlocks(event, marks, unclear) }
    var lineTooLong by rememberSaveable { mutableStateOf(false) }
    if (lineTooLong) {
        AlertDialog(
            onDismissRequest = { lineTooLong = false },
            text = { Text(stringResource(R.string.rules_line_too_long)) },
            confirmButton = {
                TextButton(onClick = { lineTooLong = false }) { Text(stringResource(R.string.ok)) }
            },
        )
    }
    Hint(stringResource(if (blocks.isEmpty()) R.string.rules_sample_empty else R.string.rules_sample_tap))
    for (block in blocks) {
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(
                    block.fields.map { stringResource(fieldText(it)) }.joinToString(", "),
                    Modifier.padding(horizontal = 12.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (line in block.lines) {
                    Line(line, transfer) {
                        val used = form.draft.withLine(line.text, block.fields)
                        lineTooLong = used == null
                        if (used != null) {
                            val open = form.draft
                            // A wording that waited for this line in another pattern leaves its place.
                            if (used.reads.size > open.reads.size) form.rearrange { it.lineUsed(open, used) }
                            form.edit { used }
                        }
                    }
                }
            }
        }
    }
    sample.event.comment?.let { comment ->
        Column {
            Text(stringResource(R.string.rules_sample_comment), style = MaterialTheme.typography.labelMedium)
            Text(comment)
        }
    }
}

@Composable
private fun Line(line: SampleLine, transfer: Boolean, onUse: () -> Unit) {
    if (line.text.isBlank()) {
        Text(" ", Modifier.padding(horizontal = 12.dp))
        return
    }
    var open by remember { mutableStateOf(false) }
    val style = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        textDecoration = TextDecoration.Underline,
    )
    val use = stringResource(R.string.rules_sample_use)
    Box {
        Column(
            Modifier.fillMaxWidth()
                .clickable(onClickLabel = use, role = Role.Button) { open = true }
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(marked(line, style))
            // The marks are named: colour and underline alone would not say what was read.
            for (mark in line.marks) {
                Hint(
                    stringResource(
                        if (mark.unclear) R.string.rules_sample_unclear else R.string.rules_sample_mark,
                        stringResource(valueText(mark.value, transfer)),
                        line.text.substring(mark.start, mark.end),
                    ),
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(use) },
                onClick = {
                    open = false
                    onUse()
                },
            )
        }
    }
}

private fun marked(line: SampleLine, style: SpanStyle): AnnotatedString = buildAnnotatedString {
    append(line.text)
    for (mark in line.marks) addStyle(style, mark.start, mark.end)
}

/** What can be a sample: what rules would read, of the app if one is chosen. */
internal fun sampleChoices(events: List<StoredEvent>, packageName: String): List<StoredEvent> = events.filter {
    it.event.type == EventType.POSTED && !it.event.isGroupSummary &&
        (packageName.isBlank() || it.event.packageName == packageName)
}

@Composable
internal fun SampleDialog(model: RuleEditorViewModel, onDismiss: () -> Unit) {
    val history by model.history.collectAsStateWithLifecycle(HistorySnapshot())
    val app = model.editing?.draft?.packageName.orEmpty()
    val events = remember(history, app) { sampleChoices(history.events, app) }
    FullDialog(stringResource(R.string.rules_sample_choose), onDismiss) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    if (history.unreadableCount > 0) {
                        Text(
                            pluralStringResource(
                                R.plurals.rules_sample_unreadable,
                                history.unreadableCount,
                                history.unreadableCount,
                            ),
                        )
                    }
                    for (note in chooserNotes(history, events.isEmpty(), app)) Text(stringResource(note))
                }
            }
            items(events, key = { it.event.id }) { stored ->
                Box(
                    Modifier.fillMaxWidth()
                        .clickable(role = Role.Button) {
                            onDismiss()
                            // A rule without an app takes that of the notification.
                            if (app.isBlank()) model.edit { it.copy(packageName = stored.event.packageName) }
                            model.pickSample(stored.event.id)
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    EventSummary(stored)
                }
                HorizontalDivider()
            }
        }
    }
}
