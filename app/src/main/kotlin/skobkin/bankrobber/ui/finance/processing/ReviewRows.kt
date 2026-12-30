package skobkin.bankrobber.ui.finance.processing

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.rules.Value
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.EventLookup
import skobkin.bankrobber.ui.finance.rules.valueText
import skobkin.bankrobber.ui.finance.transactions.amountsText
import skobkin.bankrobber.ui.finance.transactions.settlementText
import skobkin.bankrobber.ui.finance.transactions.typeText
import skobkin.bankrobber.ui.formatTime
import skobkin.bankrobber.ui.history.appName

/** One item of the list: why it waits, from which app and when, and what the rules read of it. */
@Composable
internal fun ReviewItemRow(item: ReviewItem, details: ItemDetails?, catalog: FinanceCatalog, modifier: Modifier) {
    Column(modifier) {
        if (item.unreadable) Text(stringResource(R.string.review_item_unreadable))
        val missing = details?.missing.orEmpty().map { stringResource(it) }.joinToString(", ")
        for (reason in reasonTexts(item.reasons)) {
            // What is missing by the rules of today says more than that something was.
            val text = if (reason == R.string.review_reason_missing && missing.isNotEmpty()) {
                stringResource(R.string.review_missing, missing)
            } else {
                stringResource(reason)
            }
            Text(text, style = MaterialTheme.typography.titleSmall)
        }
        if (details == null) {
            Text(stringResource(R.string.loading))
        } else {
            val event = (details.event as? EventLookup.Found)?.event?.event
            if (event == null) {
                Text(stringResource(eventProblemText(details.event)))
            } else {
                Text(event.appName() + ", " + formatTime(event.capturedAt))
            }
            details.read?.let {
                val type = stringResource(typeText(it.type))
                Text(type + ", " + amountsText(it, catalog), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (item.eventIds.size > 1) {
            Text(
                pluralStringResource(R.plurals.review_item_alerts, item.eventIds.size, item.eventIds.size),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** For the transaction screen: the source, whether it is pending, and what the rules filled in by default. */
@Composable
internal fun OriginDetails(origin: Origin, transaction: Transaction) {
    for (source in origin.sources) {
        val event = (source as? EventLookup.Found)?.event?.event
        Text(
            if (event != null) {
                stringResource(R.string.review_prepared_source, event.appName(), formatTime(event.capturedAt))
            } else {
                stringResource(
                    when (source) {
                        EventLookup.Missing -> R.string.review_prepared_source_deleted
                        EventLookup.Unreadable -> R.string.review_prepared_source_unreadable
                        else -> R.string.review_prepared_source_unavailable
                    },
                )
            },
        )
    }
    if (transaction.settlement == Settlement.PENDING) {
        val settlement = stringResource(settlementText(transaction.settlement))
        Text(stringResource(R.string.transaction_settlement_line, settlement))
    }
    DefaultLines(origin.defaults, transaction.type == TransactionType.TRANSFER)
}

@Composable
internal fun DefaultLines(defaults: List<Value>, transfer: Boolean) {
    if (defaults.isEmpty()) return
    val names = defaults.map { stringResource(valueText(it, transfer)) }.joinToString(", ")
    Text(stringResource(R.string.review_default, names))
}
