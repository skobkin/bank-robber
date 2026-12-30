package skobkin.bankrobber.ui.finance.processing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.processing.Decision
import skobkin.bankrobber.processing.DecisionState
import skobkin.bankrobber.storage.DecisionLookup
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.transactions.accountsLine
import skobkin.bankrobber.ui.finance.transactions.amountsText
import skobkin.bankrobber.ui.finance.transactions.currentLocale
import skobkin.bankrobber.ui.finance.transactions.id
import skobkin.bankrobber.ui.finance.transactions.occurrenceText
import skobkin.bankrobber.ui.finance.transactions.reviewText
import skobkin.bankrobber.ui.finance.transactions.sourceText
import skobkin.bankrobber.ui.finance.transactions.typeText
import skobkin.bankrobber.ui.formatTime

/** Why the item waits, as it was noted when the notification was recorded. */
@Composable
internal fun NotedSection(item: ItemView) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionTitle(stringResource(R.string.review_noted_title))
        if (item.state == DecisionState.UNCERTAIN) Text(stringResource(R.string.review_uncertain_why))
        val reasons = item.alerts.filter { it.eventId in item.open }
            .flatMap { (it.row as? DecisionLookup.Found)?.decision?.reasons.orEmpty() }
            .ifEmpty { item.decision.reasons }
        for (text in reasonTexts(reasons.distinct())) Text("\u2022 " + stringResource(text))
    }
}

/**
 * The notifications of an item, oldest first, with the lines that the one before did not have. With several
 * open ones, one is chosen to create a transaction from.
 */
@Composable
internal fun AlertsSection(
    item: ItemView,
    shown: String,
    catalog: FinanceCatalog,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    val choosable = item.alerts.count { it.eventId in item.open && it.event is EventLookup.Found } > 1
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle(stringResource(R.string.review_alerts_title))
        if (item.decision.marked) Text(stringResource(R.string.review_earlier_unknown))
        var previous: String? = null
        item.alerts.forEachIndexed { index, alert ->
            val event = (alert.event as? EventLookup.Found)?.event?.event
            Column(Modifier.fillMaxWidth()) {
                val time = event?.let { formatTime(it.capturedAt) }.orEmpty()
                Text(
                    stringResource(R.string.review_alert_number, index + 1, item.alerts.size, time),
                    style = MaterialTheme.typography.labelLarge,
                )
                if (event == null) {
                    Text(stringResource(eventProblemText(alert.event)))
                } else {
                    val text = sourceText(event.text)
                    for ((line, changed) in changedLines(previous, text)) {
                        // Said in words, so that it does not rest on the weight alone.
                        if (changed) {
                            Text(stringResource(R.string.review_alert_changed, line), fontWeight = FontWeight.Bold)
                        } else {
                            Text(line)
                        }
                    }
                    for (line in goneLines(previous, text)) {
                        Text(stringResource(R.string.review_alert_gone, line), fontWeight = FontWeight.Bold)
                    }
                    previous = text
                }
                val row = alert.row as? DecisionLookup.Found
                if (row?.state == DecisionState.DONE) Text(stringResource(handledText(row.decision)))
                if (alert.row == DecisionLookup.Unreadable) Text(stringResource(R.string.review_item_unreadable))
                for (link in alert.links) {
                    Text(stringResource(R.string.review_alert_linked, summary(link, catalog)))
                }
                if (choosable && alert.eventId in item.open && event != null) {
                    Choice(alert.eventId == shown, enabled, { onSelect(alert.eventId) }) {
                        Text(stringResource(R.string.review_alert_selected))
                    }
                }
            }
        }
    }
}

@Composable
private fun summary(entry: TransactionEntry, catalog: FinanceCatalog): String = when (entry) {
    is TransactionEntry.Readable -> {
        val transaction = entry.stored.transaction
        stringResource(typeText(transaction.type)) + ", " + amountsText(transaction, catalog) + ", " +
            stringResource(reviewText(transaction.review))
    }
    is TransactionEntry.Unreadable -> stringResource(R.string.transactions_unreadable_row)
}

/** What the item could be linked to, to choose from. */
@Composable
internal fun TargetsSection(
    item: ItemView,
    chosen: String?,
    catalog: FinanceCatalog,
    enabled: Boolean,
    onChoose: (String) -> Unit,
    onOpen: (String) -> Unit,
) {
    val counterpart = Decision.POSSIBLE_COUNTERPART in item.decision.reasons
    if (item.targets.isEmpty() && !item.counterparts.more && !counterpart) return
    HorizontalDivider()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.review_targets_title))
        if (item.counterparts.more) Text(stringResource(R.string.review_targets_more))
        if (item.targets.isEmpty() && !item.counterparts.more) Text(stringResource(R.string.review_targets_none))
        val locale = currentLocale()
        for (entry in item.targets) {
            Column(Modifier.fillMaxWidth()) {
                when (entry) {
                    is TransactionEntry.Readable -> {
                        val transaction = entry.stored.transaction
                        Choice(entry.id == chosen, enabled, { onChoose(entry.id) }) {
                            Column {
                                Text(stringResource(typeText(transaction.type)), style = MaterialTheme.typography.labelLarge)
                                Text(amountsText(transaction, catalog), style = MaterialTheme.typography.titleMedium)
                                accountsLine(transaction, catalog)?.let { Text(it) }
                                transaction.occurrence?.let { Text(occurrenceText(it, locale)) }
                                Text(stringResource(reviewText(transaction.review)))
                            }
                        }
                        if (isUuid(entry.id)) {
                            TextButton(onClick = dropUnlessStarted { onOpen(entry.id) }, enabled = enabled) {
                                Text(stringResource(R.string.review_open))
                            }
                        }
                    }
                    is TransactionEntry.Unreadable -> Text(stringResource(R.string.transactions_unreadable_row))
                }
            }
        }
    }
}

@Composable
private fun Choice(selected: Boolean, enabled: Boolean, onSelect: () -> Unit, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        content()
    }
}

/** Under the button that links: how much it links. */
@Composable
internal fun LinkNote(open: Int, listed: Int) {
    Text(
        if (open == 1 && listed > 1) {
            stringResource(R.string.review_link_one_of_several)
        } else {
            pluralStringResource(R.plurals.review_link_all, open, open)
        },
        style = MaterialTheme.typography.bodySmall,
    )
}

internal fun eventProblemText(lookup: EventLookup): Int = when (lookup) {
    EventLookup.Missing -> R.string.review_item_event_deleted
    EventLookup.Unreadable -> R.string.review_item_event_unreadable
    else -> R.string.review_item_event_unavailable
}
