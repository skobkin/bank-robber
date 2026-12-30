package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.isUuid
import skobkin.bankrobber.finance.transactions.Issue
import skobkin.bankrobber.finance.transactions.Review
import skobkin.bankrobber.finance.transactions.Settlement
import skobkin.bankrobber.finance.transactions.Transaction
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.storage.FinanceState
import skobkin.bankrobber.storage.TransactionEntry
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.processing.DefaultLines
import skobkin.bankrobber.ui.finance.processing.Origin
import skobkin.bankrobber.ui.finance.processing.ReviewItemRow
import skobkin.bankrobber.ui.selectedMark

@Composable
fun TransactionListScreen(
    model: TransactionListViewModel,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onNew: (() -> Unit)? = null,
    /** With these, one is picked to link or relate to; these cannot be picked. */
    linked: Set<String>? = null,
    /** While picking: what for, and why those cannot be picked. */
    pickTitle: Int = R.string.transaction_link_existing,
    takenNote: Int = R.string.transaction_already_linked,
    /** Set where the items to decide are shown above the transactions. */
    onOpenItem: ((eventId: String) -> Unit)? = null,
) {
    Screen(
        title = stringResource(if (linked == null) R.string.transactions_title else pickTitle),
        onBack = onBack,
        actions = {
            val state by model.state.collectAsStateWithLifecycle()
            val ready = state as? FinanceState.Ready
            if (onNew != null) {
                TextButton(
                    onClick = dropUnlessStarted(block = onNew),
                    enabled = ready != null && model.canChange(ready),
                ) { Text(stringResource(R.string.transaction_new)) }
            }
        },
    ) { padding ->
        FinanceContent(model, padding) { ready ->
            TransactionRows(model, ready, onOpen, linked, takenNote, onOpenItem)
        }
    }
}

@Composable
private fun TransactionRows(
    model: TransactionListViewModel,
    ready: FinanceState.Ready,
    onOpen: (String) -> Unit,
    linked: Set<String>?,
    takenNote: Int,
    onOpenItem: ((String) -> Unit)?,
) {
    val state = rememberLazyListState()
    val focus = LocalFocusManager.current
    val locale = currentLocale()
    val unknownDay = stringResource(R.string.transactions_unknown_date)
    // What belongs to another chip is not shown while the chosen one loads.
    val list = model.shown
    // Grouped, so that no day gets two headers, which would break the keys.
    val days = remember(list?.entries) {
        list?.entries.orEmpty().groupBy {
            when (it) {
                is TransactionEntry.Readable -> it.stored.transaction.sortKey.day
                is TransactionEntry.Unreadable -> it.key?.day
            }
        }.toList()
    }

    // Above the transactions that need review, and only there: a search is of transactions.
    val items = model.items.orEmpty()
        .takeIf { onOpenItem != null && model.filter == ListFilter.NEEDS_REVIEW && !model.search.active }
        .orEmpty()

    Column(Modifier.fillMaxSize()) {
        SearchBar(model.search, ready.catalog) { search ->
            state.requestScrollToItem(0)
            model.search(search)
        }
        FilterRow(model) { filter ->
            state.requestScrollToItem(0)
            model.select(filter)
        }
        // Above the rows, where it is seen wherever the list stands.
        if (model.failed) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.transactions_failed_load))
                TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = state) {
            // Stays the first item, so that what loads or arrives does not push the top out of sight.
            item(key = "top") { Spacer(Modifier.height(1.dp)) }
            if (model.search.dated) {
                item(key = "undated") { Note(stringResource(R.string.transactions_undated_left_out)) }
            }
            if (model.search.needsContent && list != null) {
                // The number is complete only once the end is reached.
                val complete = !list.loading && list.next == null
                if (!complete || list.skipped > 0) {
                    item(key = "skipped") { Note(skippedText(list.skipped, complete)) }
                }
            }
            if (model.itemsFailed && onOpenItem != null && model.filter == ListFilter.NEEDS_REVIEW) {
                item(key = "items failed") {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Text(stringResource(R.string.review_items_failed))
                        TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
            if (items.isNotEmpty()) {
                item(key = "items title") { Heading(stringResource(R.string.review_waiting_title)) }
                items(items, key = { "item ${it.eventIds.first()}" }) { item ->
                    val eventId = item.eventIds.first()
                    LaunchedEffect(eventId, model.version) { model.describe(eventId) }
                    ReviewItemRow(
                        item,
                        model.details[eventId],
                        ready.catalog,
                        Modifier.fillMaxWidth()
                            .clickable(role = Role.Button, onClick = dropUnlessStarted { onOpenItem?.invoke(eventId) })
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    HorizontalDivider()
                }
                if (days.isNotEmpty()) {
                    item(key = "transactions title") { Heading(stringResource(R.string.review_transactions_title)) }
                }
            }
            for ((day, entries) in days) {
                item(key = "day ${day ?: "unknown"}") {
                    Text(
                        if (day == null) {
                            unknownDay
                        } else {
                            dayText(day, locale, unknownDay) ?: stringResource(R.string.transactions_no_date)
                        },
                        Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                            .semantics { heading() },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                items(entries, key = { it.id }) { entry ->
                    val taken = linked != null && entry.id in linked
                    // What cannot be read cannot be picked: nothing shows what it is. It can be opened, unless
                    // its ID is damaged too.
                    val pickable =
                        if (linked == null) isUuid(entry.id) else !taken && entry is TransactionEntry.Readable
                    val open = Modifier.fillMaxWidth()
                        .clickable(enabled = pickable, role = Role.Button) {
                            // What a tap opens, a dialog too, is not to be under the keyboard of the search.
                            focus.clearFocus()
                            onOpen(entry.id)
                        }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                    when (entry) {
                        is TransactionEntry.Readable -> {
                            LaunchedEffect(entry.id, model.version) { model.origin(entry.id) }
                            TransactionRow(
                                entry.stored.transaction,
                                ready,
                                showReview = model.filter == ListFilter.ALL,
                                modifier = open,
                                origin = model.origins[entry.id],
                            )
                        }
                        is TransactionEntry.Unreadable ->
                            Column(open) { Text(stringResource(R.string.transactions_unreadable_row)) }
                    }
                    if (taken) {
                        Text(
                            stringResource(takenNote),
                            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                        )
                    }
                    HorizontalDivider()
                }
            }
            when {
                model.failed -> Unit
                list == null || list.loading || list.next != null -> item(key = "more") {
                    // Composed once it comes into view, and again after each step that did not push it out.
                    LaunchedEffect(list) { if (list?.next != null && !list.loading) model.loadMore() }
                    Progress(searching = model.search.active)
                }
                // With items there is something waiting, also without a transaction.
                list.entries.isEmpty() && items.isNotEmpty() -> Unit
                list.entries.isEmpty() -> item(key = "empty") {
                    val empty = if (model.search.active) R.string.transactions_no_results else emptyText(list.filter)
                    Text(stringResource(empty), Modifier.padding(16.dp))
                }
                model.search.active -> item(key = "end") {
                    Note(stringResource(R.string.transactions_end_of_results))
                }
            }
        }
    }
}

@Composable
private fun Progress(searching: Boolean) {
    val loading = stringResource(if (searching) R.string.transactions_searching else R.string.transactions_loading)
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
        // Told apart from a finished search, which says so too.
        if (searching) Text(loading, Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun skippedText(skipped: Int, complete: Boolean): String = when {
    skipped == 0 -> stringResource(R.string.transactions_unreadable_not_searched)
    complete -> pluralStringResource(R.plurals.transactions_skipped, skipped, skipped)
    else -> pluralStringResource(R.plurals.transactions_skipped_so_far, skipped, skipped)
}

/** One row that scrolls sideways, so that it takes little height and stays in reach. */
@Composable
private fun FilterRow(model: TransactionListViewModel, onSelect: (ListFilter) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (filter in ListFilter.entries) {
            val selected = filter == model.filter
            val view = remember { BringIntoViewRequester() }
            // With a large font the chosen chip may be beyond the edge.
            LaunchedEffect(selected) { if (selected) view.bringIntoView() }
            FilterChip(
                selected = selected,
                leadingIcon = selectedMark(selected),
                onClick = { onSelect(filter) },
                // Counts are of everything, which next to filtered rows would mislead.
                label = {
                    val counts = model.list?.counts?.takeUnless { model.search.active }
                    Text(filterText(filter, counts, model.items?.size ?: 0))
                },
                modifier = Modifier.bringIntoViewRequester(view),
            )
        }
    }
}

@Composable
private fun filterText(filter: ListFilter, counts: Map<Review, Int>?, items: Int): String = when (filter) {
    ListFilter.NEEDS_REVIEW -> if (counts == null) {
        stringResource(R.string.transactions_filter_needs_review_plain)
    } else {
        stringResource(R.string.transactions_filter_needs_review, (counts[Review.NEEDS_REVIEW] ?: 0) + items)
    }
    ListFilter.DRAFTS -> if (counts == null) {
        stringResource(R.string.transactions_filter_drafts_plain)
    } else {
        stringResource(R.string.transactions_filter_drafts, counts[Review.DRAFT] ?: 0)
    }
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
internal fun TransactionRow(
    transaction: Transaction,
    ready: FinanceState.Ready,
    showReview: Boolean,
    modifier: Modifier = Modifier,
    origin: Origin? = null,
) {
    val catalog = ready.catalog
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
        (transaction.merchant ?: transaction.description)?.let {
            Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (origin != null) {
            val several = origin.sources.size > 1
            Text(stringResource(if (several) R.string.review_prepared_several else R.string.review_prepared))
            DefaultLines(origin.defaults)
        }
        if (showReview && !ignored) Text(stringResource(reviewText(transaction.review)), color = muted)
        if (transaction.settlement != Settlement.UNKNOWN) {
            val settlement = stringResource(settlementText(transaction.settlement))
            Text(stringResource(R.string.transaction_settlement_line, settlement), color = muted)
        }
        val gaps = gaps(transaction, catalog, ready.readOnly)
        val transfer = transaction.type == TransactionType.TRANSFER

        @Composable
        fun names(issues: List<Issue>) = issues.map { stringResource(issueText(it, transfer)) }.distinct()
        val missing = names(gaps.missing)
        val other = names(gaps.other) +
            listOfNotNull(if (gaps.unchecked) stringResource(R.string.transaction_unchecked) else null)
        val lines = listOfNotNull(
            missing.takeIf { it.isNotEmpty() }
                ?.let { stringResource(R.string.transaction_issues_line, it.joinToString(", ")) },
        ) + other
        for (line in lines) {
            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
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
