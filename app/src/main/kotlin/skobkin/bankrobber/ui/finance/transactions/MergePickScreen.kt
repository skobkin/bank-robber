package skobkin.bankrobber.ui.finance.transactions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.dropUnlessStarted
import skobkin.bankrobber.R
import skobkin.bankrobber.finance.transactions.TransactionType
import skobkin.bankrobber.ui.Screen
import skobkin.bankrobber.ui.finance.FinanceContent
import skobkin.bankrobber.ui.finance.institutions.LeaveEffect

/** The list in selection mode: only what can be the other side, the nearest in time first. */
@Composable
fun MergePickScreen(model: MergePickViewModel, onBack: () -> Unit, onPick: (String) -> Unit) {
    LeaveEffect(model) { onBack() }
    Screen(title = stringResource(R.string.merge_pick_title), onBack = onBack) { padding ->
        FinanceContent(model, padding) { ready ->
            val candidates = model.candidates
            val locale = currentLocale()
            LazyColumn(Modifier.fillMaxSize()) {
                item(key = "top") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        if (model.failed) {
                            Text(stringResource(R.string.transactions_failed_load))
                            TextButton(onClick = model::refresh) { Text(stringResource(R.string.retry)) }
                        }
                        if (candidates != null) {
                            val expense = candidates.base.type == TransactionType.EXPENSE
                            Text(
                                stringResource(
                                    if (expense) R.string.merge_pick_incomes else R.string.merge_pick_expenses,
                                ),
                            )
                            val left = candidates.leftOut
                            if (left > 0) Text(pluralStringResource(R.plurals.merge_pick_left_out, left, left))
                        }
                    }
                }
                items(candidates?.entries.orEmpty(), key = { it.id.value }) { entry ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable(role = Role.Button, onClick = dropUnlessStarted { onPick(entry.id.value) })
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        // The rows have no day headers, as they are not in the order of the days.
                        Text(
                            entry.occurrence?.let { occurrenceText(it, locale) }
                                ?: stringResource(R.string.transactions_no_date),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        TransactionRow(entry, ready, showReview = true)
                    }
                    HorizontalDivider()
                }
                when {
                    model.failed -> Unit
                    candidates == null || candidates.loading -> item(key = "loading") {
                        val loading = stringResource(R.string.transactions_loading)
                        CircularProgressIndicator(Modifier.padding(16.dp).semantics { contentDescription = loading })
                    }
                    candidates.entries.isEmpty() -> item(key = "empty") {
                        Text(stringResource(R.string.merge_pick_empty), Modifier.padding(16.dp))
                    }
                }
            }
        }
    }
}
