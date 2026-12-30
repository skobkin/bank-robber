package skobkin.bankrobber.ui.detail

import androidx.compose.ui.Alignment
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.ui.ConfirmDialog
import skobkin.bankrobber.ui.finance.LocalReadOnly
import skobkin.bankrobber.ui.finance.institutions.SectionTitle
import skobkin.bankrobber.ui.finance.problemTitle
import skobkin.bankrobber.ui.finance.transactions.amountsText
import skobkin.bankrobber.ui.finance.transactions.id
import skobkin.bankrobber.ui.finance.transactions.reviewText
import skobkin.bankrobber.ui.finance.transactions.typeText

/** Where the transactions of a notification lead. */
class TransactionActions(
    val open: (String) -> Unit,
    /** With the transactions that are shown as linked. */
    val create: (shown: Set<String>) -> Unit,
    val link: () -> Unit,
    val check: () -> Unit,
)

/** The transactions that rest on the shown notification. */
@Composable
internal fun EventTransactions(model: EventDetailViewModel, actions: TransactionActions) {
    val finance by model.financeState.collectAsStateWithLifecycle()
    val ready = finance as? FinanceState.Ready
    val links = model.links
    var unlinking by rememberSaveable { mutableStateOf<String?>(null) }

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.transactions_title))
        // Also without the financial data: the check says itself what it cannot read.
        OutlinedButton(onClick = dropUnlessStarted(block = actions.check)) {
            Text(stringResource(R.string.rules_check))
        }
        val problem = (finance as? FinanceState.Unavailable)?.problem
        if (problem != null) {
            Text(stringResource(problemTitle(problem)))
            RetryFinance(model)
            return@Column
        }
        if (model.linksFailed) {
            Text(stringResource(R.string.transactions_failed_load))
            TextButton(onClick = model::retryLinks) { Text(stringResource(R.string.retry)) }
        } else if (ready == null || links == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Text(stringResource(R.string.transactions_loading))
            }
        }
        if (ready == null || links == null) return@Column
        if (ready.readOnly) {
            Text(stringResource(R.string.finance_read_only_title))
            Text(pluralStringResource(R.plurals.finance_unreadable, ready.unreadable, ready.unreadable))
            RetryFinance(model)
        }
        CompositionLocalProvider(LocalReadOnly provides ready.readOnly) {
            for (entry in links) {
                LinkedTransaction(
                    entry,
                    ready.catalog,
                    // One with a damaged ID cannot be named to anything.
                    canOpen = isUuid(entry.id),
                    canUnlink = !ready.readOnly && isUuid(entry.id),
                    onOpen = dropUnlessStarted { actions.open(entry.id) },
                    onUnlink = dropUnlessStarted { unlinking = entry.id },
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val create = dropUnlessStarted { actions.create(links.mapTo(HashSet()) { it.id }) }
            OutlinedButton(onClick = create, enabled = !ready.readOnly) {
                Text(
                    stringResource(
                        if (links.isEmpty()) R.string.transaction_create else R.string.transaction_add_another,
                    ),
                )
            }
            OutlinedButton(onClick = dropUnlessStarted(block = actions.link), enabled = !ready.readOnly) {
                Text(stringResource(R.string.transaction_link_existing))
            }
        }
    }

    unlinking?.let { id ->
        ConfirmDialog(
            title = stringResource(R.string.transaction_unlink_title),
            text = stringResource(R.string.transaction_unlink_body),
            confirm = stringResource(R.string.transaction_unlink),
            onConfirm = {
                unlinking = null
                model.unlink(id)
            },
            onDismiss = { unlinking = null },
        )
    }
}

/** Reads the finance storage again, for either of its problems. */
@Composable
private fun RetryFinance(model: EventDetailViewModel) {
    TextButton(onClick = model::retryFinance, enabled = !model.retrying) { Text(stringResource(R.string.retry)) }
}

@Composable
private fun LinkedTransaction(
    entry: TransactionEntry,
    catalog: FinanceCatalog,
    canOpen: Boolean,
    canUnlink: Boolean,
    onOpen: () -> Unit,
    onUnlink: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        val open = Modifier.clickable(enabled = canOpen, role = Role.Button, onClick = onOpen)
        Column(Modifier.fillMaxWidth().then(open).heightIn(min = 48.dp)) {
            when (entry) {
                is TransactionEntry.Readable -> {
                    val transaction = entry.stored.transaction
                    Text(stringResource(typeText(transaction.type)), style = MaterialTheme.typography.labelLarge)
                    Text(amountsText(transaction, catalog), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(reviewText(transaction.review)))
                }
                is TransactionEntry.Unreadable -> Text(stringResource(R.string.transactions_unreadable_row))
            }
        }
        TextButton(onClick = onUnlink, enabled = canUnlink) { Text(stringResource(R.string.transaction_unlink)) }
    }
}
