package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.FinanceCatalog
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.finance.transactions.issues
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.selectedMark

@Composable
fun TransactionListScreen(model: TransactionListViewModel, onBack: () -> Unit, onOpen: (String) -> Unit) {
    Screen(title = stringResource(R.string.transactions_title), onBack = onBack) { padding ->
        FinanceContent(model, padding) { ready -> TransactionRows(model, ready.catalog, onOpen) }
    }
}

@Composable
private fun TransactionRows(model: TransactionListViewModel, catalog: FinanceCatalog, onOpen: (String) -> Unit) {
    val state = rememberLazyListState()
    val locale = currentLocale()
    // What belongs to another chip is not shown while the chosen one loads.
    val list = model.list?.takeIf { it.filter == model.filter }
    // Grouped, so that no day gets two headers, which would break the keys.
    val days = remember(list?.entries) {
        list?.entries.orEmpty().groupBy {
            when (it) {
                is TransactionEntry.Readable -> it.stored.transaction.sortKey.day
                is TransactionEntry.Unreadable -> it.key.day
            }
        }.toList()
    }

    LazyColumn(Modifier.fillMaxSize(), state = state) {
        item(key = "filters") {
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (filter in ListFilter.entries) {
                    val selected = filter == model.filter
                    FilterChip(
                        selected = selected,
                        leadingIcon = selectedMark(selected),
                        onClick = {
                            state.requestScrollToItem(0)
                            model.select(filter)
                        },
                        label = { Text(filterText(filter, model.list?.counts.orEmpty())) },
                    )
                }
            }
        }
        for ((day, entries) in days) {
            item(key = "day $day") {
                Text(
                    dayText(day, locale) ?: stringResource(R.string.transactions_no_date),
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            items(entries, key = { it.id }) { entry ->
                val open = Modifier.fillMaxWidth()
                    .clickable(role = Role.Button) { onOpen(entry.id) }
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                when (entry) {
                    is TransactionEntry.Readable -> TransactionRow(
                        entry.stored.transaction,
                        catalog,
                        showReview = model.filter == ListFilter.ALL,
                        modifier = open,
                    )
                    is TransactionEntry.Unreadable ->
                        Column(open) { Text(stringResource(R.string.transactions_unreadable_row)) }
                }
                HorizontalDivider()
            }
        }
        when {
            list?.failed == true -> item(key = "failed") {
                Column(Modifier.padding(16.dp)) {
                    Text(stringResource(R.string.transactions_failed_load))
                    TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
                }
            }
            list == null || list.loading || list.next != null -> item(key = "more") {
                // Composed once it comes into view, and again after each step that did not push it out.
                LaunchedEffect(list) { if (list?.next != null) model.loadMore() }
                val loading = stringResource(R.string.transactions_loading)
                CircularProgressIndicator(Modifier.padding(16.dp).semantics { contentDescription = loading })
            }
            list.entries.isEmpty() -> item(key = "empty") {
                Text(stringResource(emptyText(list.filter)), Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun filterText(filter: ListFilter, counts: Map<Review, Int>): String = when (filter) {
    ListFilter.NEEDS_REVIEW ->
        stringResource(R.string.transactions_filter_needs_review, counts[Review.NEEDS_REVIEW] ?: 0)
    ListFilter.DRAFTS -> stringResource(R.string.transactions_filter_drafts, counts[Review.DRAFT] ?: 0)
    ListFilter.APPROVED -> stringResource(R.string.transactions_filter_approved)
    ListFilter.IGNORED -> stringResource(R.string.transactions_filter_ignored)
    ListFilter.ALL -> stringResource(R.string.transactions_filter_all)
}

private fun emptyText(filter: ListFilter): Int = when (filter) {
    ListFilter.NEEDS_REVIEW -> R.string.transactions_empty_needs_review
    ListFilter.DRAFTS -> R.string.transactions_empty_drafts
    ListFilter.APPROVED -> R.string.transactions_empty_approved
    ListFilter.IGNORED -> R.string.transactions_empty_ignored
    ListFilter.ALL -> R.string.transactions_empty_all
}

@Composable
private fun TransactionRow(
    transaction: Transaction,
    catalog: FinanceCatalog,
    showReview: Boolean,
    modifier: Modifier = Modifier,
) {
    val ignored = transaction.review == Review.IGNORED
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier) {
        // A boxed word, so that it stands apart without relying on color.
        if (ignored) IgnoredMark(Modifier.padding(bottom = 4.dp))
        Text(stringResource(typeText(transaction.type)), style = MaterialTheme.typography.labelLarge, color = muted)
        Text(amountsText(transaction, catalog), style = MaterialTheme.typography.titleMedium)
        moneyText(transaction.original, catalog)?.let {
            Text(stringResource(R.string.transaction_original_line, it))
        }
        accountsLine(transaction, catalog)?.let { Text(it, color = muted) }
        (transaction.merchant ?: transaction.description)?.let { Text(it) }
        if (showReview && !ignored) Text(stringResource(reviewText(transaction.review)), color = muted)
        if (transaction.settlement != Settlement.UNKNOWN) {
            Text(stringResource(settlementText(transaction.settlement)), color = muted)
        }
        val gaps = issues(transaction, catalog)
        if (gaps.isNotEmpty()) {
            val transfer = transaction.type == TransactionType.TRANSFER
            val names = gaps.map { stringResource(issueText(it, transfer)) }.distinct()
            Text(
                stringResource(R.string.transaction_issues_line, names.joinToString(", ")),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
internal fun IgnoredMark(modifier: Modifier = Modifier) {
    Surface(
        modifier,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            stringResource(R.string.transaction_review_ignored),
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
